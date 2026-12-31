#!/usr/bin/env python3
"""Discover and invoke an approved fixture tool over MCP Streamable HTTP."""

import argparse
import getpass
import http.client
import json
import os
from statistics import median
from time import perf_counter


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8080)
    parser.add_argument("--tool", choices=("getOrder", "getOrderStatus", "getStock"), default="getOrder")
    parser.add_argument("--samples", type=int, default=1)
    parser.add_argument("--warmup", type=int, default=0)
    parser.add_argument("--order-id", default="A-100")
    parser.add_argument("--sku", default="SKU-100")
    parser.add_argument("--tag", default="QA + café & priority=1")
    args = parser.parse_args()
    if not 1 <= args.port <= 65535:
        parser.error("--port must be between 1 and 65535")
    if args.samples < 1 or args.warmup < 0:
        parser.error("--samples must be positive and --warmup must be nonnegative")

    token = os.environ.get("APIBRIDGE_TOOL_TOKEN") or getpass.getpass("Tool bearer token: ")
    headers = {
        "Authorization": f"Bearer {token}",
        "Accept": "application/json, text/event-stream",
        "Content-Type": "application/json",
    }
    protocol = "2025-11-25"
    connection = http.client.HTTPConnection("127.0.0.1", args.port, timeout=6)

    def send(method, request_id=None, params=None):
        message = {"jsonrpc": "2.0", "method": method}
        if request_id is not None:
            message["id"] = request_id
        if params is not None:
            message["params"] = params
        connection.request("POST", "/mcp", json.dumps(message), headers)
        response = connection.getresponse()
        body = response.read()
        if response.status != (202 if request_id is None else 200):
            raise SystemExit(f"HTTP {response.status} from {method}. Check the demo port and tool bearer.")
        if request_id is None:
            return None

        result = json.loads(body)
        if result.get("id") != request_id or "result" not in result:
            raise SystemExit(f"MCP request failed for {method}.")
        value = result["result"]
        if method == "tools/call":
            request_id_header = response.getheader("X-Request-Id")
            if not request_id_header or value.get("_meta", {}).get("dev.apibridge/requestId") != request_id_header:
                raise SystemExit("The MCP result and HTTP response did not share a request ID.")
        return value

    try:
        initialize = send("initialize", 1, {
            "protocolVersion": protocol,
            "capabilities": {},
            "clientInfo": {"name": "APIBridge smoke client", "version": "0.1.0"},
        })
        if initialize["protocolVersion"] != protocol:
            raise SystemExit("The server did not negotiate the expected protocol version.")
        headers["MCP-Protocol-Version"] = protocol
        send("notifications/initialized")

        names = [tool["name"] for tool in send("tools/list", 2)["tools"]]
        inventory = args.tool == "getStock"
        tool = "inventory_getStock" if inventory else "orders_" + args.tool
        argument_name, result_id, resource_id = (
            ("sku", "sku", args.sku) if inventory else ("orderId", "id", args.order_id)
        )
        if tool not in names:
            raise SystemExit(f"Approve {args.tool} in the operator console, then run the client again.")
        print("Discovered " + ", ".join(names))
        arguments = {argument_name: resource_id, "tag": args.tag}
        samples, errors, payload = [], 0, None
        for index in range(args.warmup + args.samples):
            start = perf_counter()
            result = send("tools/call", index + 3, {"name": tool, "arguments": arguments})
            elapsed = 1000 * (perf_counter() - start)
            if index >= args.warmup:
                samples.append(elapsed)
            if result.get("isError"):
                if index < args.warmup or args.samples == 1:
                    raise SystemExit(result["content"][0]["text"])
                errors += 1
                continue
            payload = result["structuredContent"]
            if payload.get(result_id) != resource_id or payload.get("tag") != args.tag:
                raise SystemExit("The structured result did not match the requested resource and tag.")
        if payload is not None:
            print(json.dumps(payload, ensure_ascii=False, indent=2))
        if args.samples > 1:
            ordered = sorted(samples)
            p95 = ordered[(95 * len(ordered) + 99) // 100 - 1]
            print(f"calls={len(samples)} errors={errors} p50_ms={median(samples):.2f} p95_ms={p95:.2f} "
                  f"max_ms={ordered[-1]:.2f}")
        if errors:
            raise SystemExit(1)
    except (OSError, http.client.HTTPException) as error:
        raise SystemExit(f"Could not connect to the local MCP endpoint ({type(error).__name__}).") from None
    finally:
        connection.close()


if __name__ == "__main__":
    main()
