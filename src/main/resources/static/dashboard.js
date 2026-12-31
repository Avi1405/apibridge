"use strict";

const byId = id => document.getElementById(id);
const MAX_OPENAPI_BYTES = 64 * 1024;
const access = byId("access-status");
const accessFeedback = byId("access-feedback");
const tokenInput = byId("admin-token");
const sourceSelect = byId("source-id");
const importButton = byId("import-demo");
const uploadFile = byId("openapi-file");
const uploadButton = byId("upload-openapi");
const applyButton = byId("apply-import");
const uploadFeedback = byId("upload-feedback");
const refreshButton = byId("refresh");
const connectButton = byId("connect");
const disconnectButton = byId("disconnect");
const endpoint = byId("mcp-url");
endpoint.value = new URL("/mcp", location.origin).href;

const DEFAULT_SOURCE = "orders";
let sourceId = DEFAULT_SOURCE;
let operatorToken = "";
let busy = false;
let catalog = { imported: false, operations: [] };
let audit = [];
let preview = null;

async function request(path, options = {}) {
    const headers = { ...options.headers, Authorization: "Bearer " + operatorToken };
    if (options.body) headers["Content-Type"] = "application/json";
    const response = await fetch("/api/v1" + path, { ...options, headers, credentials: "omit" });
    const body = await response.json();
    if (!response.ok) {
        if (response.status === 401) disconnect();
        throw new Error(body.detail || "The request could not be completed.");
    }
    return body;
}

function sourceLabel(id = sourceId) {
    if (id === DEFAULT_SOURCE) return "Orders";
    if (id === "inventory") return "Inventory";
    return id;
}

function sourceRequest(path, options = {}, id = sourceId) {
    return request(path + "?sourceId=" + encodeURIComponent(id), options);
}

function setSources(ids) {
    sourceSelect.replaceChildren(...ids.map(id => new Option(sourceLabel(id), id)));
}

function message(text, error = false, feedback = accessFeedback) {
    feedback.textContent = text;
    feedback.dataset.error = String(error);
}

function disconnect() {
    operatorToken = "";
    sourceId = DEFAULT_SOURCE;
    setSources([DEFAULT_SOURCE]);
    catalog = { imported: false, operations: [] };
    audit = [];
    preview = null;
    tokenInput.value = "";
    uploadFile.value = "";
    message("", false, uploadFeedback);
    render();
}

function cell(row, value, code = false) {
    const td = row.insertCell();
    if (code) {
        const element = document.createElement("code");
        element.textContent = value;
        td.append(element);
    } else {
        td.textContent = value;
    }
    return td;
}

function showRows(section, hasRows, emptyMessage) {
    byId(section + "-content").hidden = !hasRows;
    const empty = byId(section + "-empty");
    empty.hidden = hasRows;
    empty.textContent = emptyMessage;
    const rows = byId(section + "-rows");
    rows.replaceChildren();
    return rows;
}

function render() {
    const connected = Boolean(operatorToken);
    access.textContent = connected ? "Operator connected" : "Operator disconnected";
    access.classList.toggle("connected", connected);
    byId("connect-form").hidden = connected;
    disconnectButton.hidden = !connected;
    disconnectButton.disabled = busy;
    connectButton.disabled = busy;
    sourceSelect.disabled = !connected || busy;
    sourceSelect.value = sourceId;
    byId("catalog-label").textContent = sourceLabel() + " OpenAPI catalog";
    importButton.disabled = !connected || busy || catalog.imported;
    importButton.textContent = catalog.imported ? sourceLabel() + " imported" : "Import " + sourceLabel();
    uploadFile.disabled = !connected || busy;
    uploadButton.disabled = !connected || busy;
    applyButton.disabled = !connected || busy || !preview;
    refreshButton.disabled = !connected || busy;
    byId("import-preview").hidden = !preview;
    if (preview) {
        const candidate = preview.result.operations;
        const retained = candidate.filter(operation => operation.approved).map(operation => operation.operationId);
        const revoked = preview.result.revokedOperationIds;
        byId("preview-operations").textContent = candidate.length + " candidate operations, "
            + candidate.filter(operation => operation.eligible).length + " eligible.";
        byId("preview-retained").textContent = "Retained approvals: " + (retained.join(", ") || "None");
        const revokedText = byId("preview-revoked");
        revokedText.textContent = "Revoked approvals: " + (revoked.join(", ") || "None");
        revokedText.classList.toggle("warning", revoked.length > 0);
    }

    const rows = showRows("operations", catalog.operations.length > 0, connected
        ? "Import the demo or upload a compatible contract for " + sourceLabel() + "."
        : "Connect as an operator to view operations.");
    for (const operation of catalog.operations) {
        const row = rows.insertRow();
        const path = cell(row, operation.path, true);
        const method = document.createElement("span");
        method.className = operation.method === "GET" ? "method" : "method write";
        method.textContent = operation.method;
        path.prepend(method);
        cell(row, operation.toolName || "—", Boolean(operation.toolName));
        const approval = cell(row, "");
        const state = document.createElement("span");
        state.className = operation.approved ? "status success" : "status";
        state.textContent = operation.eligible ? (operation.approved ? "Approved" : "Pending") : "Ineligible";
        approval.append(state);
        if (operation.eligible) {
            const button = document.createElement("button");
            button.type = "button";
            button.disabled = busy;
            button.textContent = operation.approved ? "Revoke" : "Approve";
            button.setAttribute("aria-label", button.textContent + " " + operation.operationId);
            button.addEventListener("click", () => run(async () => {
                const updated = await sourceRequest("/operations/" + encodeURIComponent(operation.operationId) + "/approval", {
                    method: "PUT",
                    body: JSON.stringify({ approved: !operation.approved })
                });
                catalog.operations = catalog.operations.map(item =>
                    item.operationId === updated.operationId ? updated : item);
                preview = null;
                message("", false, uploadFeedback);
                message(updated.approved ? "Operation approved. Refresh tools in your MCP client." : "Operation revoked.");
            }));
            approval.append(button);
        }
    }

    const events = showRows("audit", audit.length > 0, connected
        ? "Tool outcomes will appear here after an MCP call."
        : "Connect as an operator to view the audit.");
    for (const event of audit) {
        const row = events.insertRow();
        row.title = "Invocation " + event.invocationId;
        cell(row, new Date(event.occurredAt).toLocaleString());
        cell(row, event.clientId, true);
        cell(row, event.tool, true);
        const outcome = cell(row, event.outcome, true);
        if (event.outcome === "SUCCESS") outcome.classList.add("success");
        cell(row, event.durationMs + " ms");
    }
}

async function run(action, feedback = accessFeedback) {
    if (busy) return;
    busy = true;
    // Keep the login form available until credentials have been verified.
    connectButton.disabled = true;
    sourceSelect.disabled = true;
    importButton.disabled = true;
    uploadFile.disabled = true;
    uploadButton.disabled = true;
    applyButton.disabled = true;
    refreshButton.disabled = true;
    disconnectButton.disabled = true;
    message("", false, feedback);
    try {
        await action();
    } catch (error) {
        message(error.message, true, feedback);
    } finally {
        busy = false;
        render();
    }
}

async function load() {
    const [nextCatalog, nextAudit] = await Promise.all([sourceRequest("/operations"), request("/audit")]);
    catalog = nextCatalog;
    audit = nextAudit.events;
}

byId("connect-form").addEventListener("submit", event => {
    event.preventDefault();
    run(async () => {
        operatorToken = tokenInput.value.trim();
        try {
            const { sourceIds } = await request("/sources");
            await load();
            setSources(sourceIds);
            tokenInput.value = "";
            message("Operator authenticated.");
        } catch (error) {
            disconnect();
            tokenInput.focus();
            throw error;
        }
    });
});

disconnectButton.addEventListener("click", () => {
    disconnect();
    message("");
    tokenInput.focus();
});
sourceSelect.addEventListener("change", () => {
    const selected = sourceSelect.value;
    run(async () => {
        const nextCatalog = await sourceRequest("/operations", {}, selected);
        sourceId = selected;
        catalog = nextCatalog;
        preview = null;
        uploadFile.value = "";
        message("", false, uploadFeedback);
    });
});
importButton.addEventListener("click", () => run(async () => {
    catalog = await sourceRequest("/imports/demo", { method: "POST" });
    preview = null;
    message("", false, uploadFeedback);
    message(sourceLabel() + " contract imported.");
}));
uploadFile.addEventListener("change", () => {
    preview = null;
    message("", false, uploadFeedback);
    render();
});
byId("upload-form").addEventListener("submit", event => {
    event.preventDefault();
    const file = uploadFile.files[0];
    if (!file) return;
    run(async () => {
        preview = null;
        if (file.size > MAX_OPENAPI_BYTES) throw new Error("Choose a JSON file of 64 KiB or less.");
        const result = await sourceRequest("/imports/openapi/preview", { method: "POST", body: file });
        preview = { file, result };
        message("Preview ready. Review the approval changes and apply the import.", false, uploadFeedback);
    }, uploadFeedback);
});
applyButton.addEventListener("click", () => {
    if (!preview) return;
    run(async () => {
        const reviewed = preview;
        preview = null;
        catalog = await sourceRequest("/imports/openapi", {
            method: "POST",
            headers: {
                "X-APIBridge-Catalog-Revision": reviewed.result.catalogRevision,
                "X-APIBridge-Preview-Token": reviewed.result.previewToken
            },
            body: reviewed.file
        });
        uploadFile.value = "";
        message(sourceLabel() + " contract uploaded.", false, uploadFeedback);
    }, uploadFeedback);
});
refreshButton.addEventListener("click", () => run(load));

byId("copy-endpoint").addEventListener("click", async event => {
    const button = event.currentTarget;
    try {
        await navigator.clipboard.writeText(endpoint.value);
        button.textContent = "Copied";
        setTimeout(() => { button.textContent = "Copy"; }, 1500);
    } catch {
        endpoint.select();
    }
});

render();
