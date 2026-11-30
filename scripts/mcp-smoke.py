#!/usr/bin/env python3
"""Discover and invoke the approved Orders tool over MCP Streamable HTTP."""

import argparse
import getpass
import http.client
import json
import os


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8080)
    parser.add_argument("--order-id", default="A-100")
    parser.add_argument("--tag", default="QA + café & priority=1")
    args = parser.parse_args()
    if not 1 <= args.port <= 65535:
        parser.error("--port must be between 1 and 65535")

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
        return result["result"]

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
        if "orders_getOrder" not in names:
            raise SystemExit("Approve getOrder in the operator console, then run the client again.")
        print("Discovered " + ", ".join(names))
        arguments = {"orderId": args.order_id, "tag": args.tag}
        result = send("tools/call", 3, {"name": "orders_getOrder", "arguments": arguments})
        if result.get("isError"):
            raise SystemExit(result["content"][0]["text"])
        order = result["structuredContent"]
        if order.get("id") != args.order_id or order.get("tag") != args.tag:
            raise SystemExit("The structured result did not match the requested order and tag.")
        print(json.dumps(order, ensure_ascii=False, indent=2))
    except (OSError, http.client.HTTPException) as error:
        raise SystemExit(f"Could not connect to the local MCP endpoint ({type(error).__name__}).") from None
    finally:
        connection.close()


if __name__ == "__main__":
    main()
