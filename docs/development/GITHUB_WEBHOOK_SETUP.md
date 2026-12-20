# GitHub Webhook Setup Guide

> **Status:** Phase 1E — Webhook Ingestion & Job Scheduling

---

## 1. Endpoint & Required Headers

- **Endpoint:** `POST /api/webhooks/github`
- **Required Headers:**
  - `X-Hub-Signature-256`: `sha256=<hex>` HMAC-SHA256 digest computed over raw request body bytes.
  - `X-GitHub-Delivery`: Unique UUID per delivery.
  - `X-GitHub-Event`: GitHub event name (e.g., `pull_request`).

---

## 2. Environment Configuration

Configure `GITHUB_WEBHOOK_SECRET` in `.env` (never commit `.env` or real secrets):

```dotenv
GITHUB_WEBHOOK_SECRET=replace_with_random_local_secret
QUILL_JOBS_QUEUE_KEY=quill:jobs:notify
```

If `GITHUB_WEBHOOK_SECRET` is empty or unset, `GitHubWebhookSignatureVerifier` **fails closed** and rejects all webhook requests with `401 Unauthorized`.

---

## 3. Local Testing (PowerShell)

Use a local tunnel (e.g., `smee` or `ngrok`) to forward GitHub App webhook deliveries to `http://localhost:8080/api/webhooks/github`, or send a signed test request using PowerShell:

```powershell
$secret = "replace_with_random_local_secret"
$body = '{"action":"ping"}'
$hmac = [System.Security.Cryptography.HMACSHA256]::new([Text.Encoding]::UTF8.GetBytes($secret))
$sig = "sha256=" + ([BitConverter]::ToString($hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes($body))) -replace "-", "").ToLower()

Invoke-RestMethod -Method Post -Uri "http://localhost:8080/api/webhooks/github" `
  -Headers @{ "X-Hub-Signature-256" = $sig; "X-GitHub-Delivery" = [guid]::NewGuid().ToString(); "X-GitHub-Event" = "ping" } `
  -ContentType "application/json" -Body $body
```
