# USSDPay Agent API Documentation

## Overview

The USSDPay Agent API enables external agents (bots, services, orchestrators) to automate UPI transactions via USSD. This document covers the agent-related endpoints added in Phase 1.

## Base URL

```
http://127.0.0.1:8099  (local device)
https://<tunnel-url>.trycloudflare.com  (remote access)
```

## Authentication

All endpoints require the `x-api-key` header with a valid API key:

```bash
curl -H "x-api-key: your-api-key-here" https://api.example.com/api/v1/balance
```

## Phase 1: Agent Registration API

### 1. Register Agent

Creates a new external agent with specific capabilities.

**Endpoint**: `POST /api/v1/agents/register`

**Request**:
```json
{
  "name": "Anthropic Payment Agent",
  "description": "AI agent for handling payments",
  "capabilities": [
    "can.check.balance",
    "can.send.money",
    "can.view.transactions"
  ],
  "webhookUrl": "https://agent-service.example.com/webhook",
  "webhookSecret": "secret-key-for-hmac",
  "maxRequestsPerMinute": 20,
  "notes": "Production deployment"
}
```

**Response** (201 Created):
```json
{
  "agentId": "agent-a1b2c3d4",
  "apiKey": "00f3d4f5e6f7g8h9i0j1k2l3m4n5o6p7",
  "agent": {
    "agentId": "agent-a1b2c3d4",
    "name": "Anthropic Payment Agent",
    "description": "AI agent for handling payments",
    "capabilities": [
      "can.check.balance",
      "can.send.money",
      "can.view.transactions"
    ],
    "isActive": true,
    "createdAt": 1709023456000,
    "lastSeenAt": 0,
    "hasWebhook": true
  },
  "message": "Agent registered successfully. Store the API key securely."
}
```

**Note**: The API key is only shown once at registration. Store it securely.

---

### 2. Get Agent Details

Retrieve information about a specific agent.

**Endpoint**: `GET /api/v1/agents/{agentId}`

**Response** (200 OK):
```json
{
  "agentId": "agent-a1b2c3d4",
  "name": "Anthropic Payment Agent",
  "description": "AI agent for handling payments",
  "capabilities": [
    "can.check.balance",
    "can.send.money",
    "can.view.transactions"
  ],
  "isActive": true,
  "createdAt": 1709023456000,
  "lastSeenAt": 1709023600000,
  "hasWebhook": true
}
```

---

### 3. List All Agents

Retrieve all registered agents (admin only).

**Endpoint**: `GET /api/v1/agents`

**Response** (200 OK):
```json
{
  "agents": [
    {
      "agentId": "agent-a1b2c3d4",
      "name": "Anthropic Payment Agent",
      ...
    },
    {
      "agentId": "agent-b2c3d4e5",
      "name": "Test Agent",
      ...
    }
  ],
  "count": 2
}
```

---

### 4. Update Agent

Update agent configuration (name, capabilities, webhook, etc.).

**Endpoint**: `PUT /api/v1/agents/{agentId}`

**Request**:
```json
{
  "name": "Updated Agent Name",
  "capabilities": [
    "can.check.balance",
    "can.send.money"
  ],
  "maxRequestsPerMinute": 15
}
```

**Response** (200 OK):
```json
{
  "agentId": "agent-a1b2c3d4",
  "name": "Updated Agent Name",
  ...
}
```

---

### 5. Deactivate Agent

Disable an agent (prevents API calls).

**Endpoint**: `POST /api/v1/agents/{agentId}/deactivate`

**Response** (200 OK):
```json
{
  "success": true,
  "message": "Agent deactivated"
}
```

---

### 6. Activate Agent

Re-enable a deactivated agent.

**Endpoint**: `POST /api/v1/agents/{agentId}/activate`

**Response** (200 OK):
```json
{
  "success": true,
  "message": "Agent activated"
}
```

---

### 7. Delete Agent

Permanently remove an agent.

**Endpoint**: `DELETE /api/v1/agents/{agentId}`

**Response** (200 OK):
```json
{
  "success": true,
  "message": "Agent deleted"
}
```

---

### 8. Get Agent Stats

Retrieve statistics about agent activity.

**Endpoint**: `GET /api/v1/agents/{agentId}/stats`

**Response** (200 OK):
```json
{
  "agentId": "agent-a1b2c3d4",
  "isActive": true,
  "createdAt": 1709023456000,
  "lastSeenAt": 1709023600000,
  "capabilities": [
    "can.check.balance",
    "can.send.money",
    "can.view.transactions"
  ]
}
```

---

## Phase 1: Job Queue API

### 1. Create Job

Submit an asynchronous job for processing.

**Endpoint**: `POST /api/v1/jobs`

**Request**:
```json
{
  "jobType": "send_money",
  "payload": {
    "recipient": "user@upi",
    "amount": "500",
    "remarks": "payment"
  },
  "maxAttempts": 3,
  "priority": "NORMAL"
}
```

**Response** (202 Accepted):
```json
{
  "jobId": "550e8400-e29b-41d4-a716-446655440000",
  "status": "QUEUED",
  "message": "Job queued for processing",
  "estimatedWaitTime": "< 5 seconds"
}
```

**Job Types**:
- `balance_check` - Check account balance
- `send_money` - Send money to VPA or mobile
- `get_statement` - Get mini statement
- `batch_send` - Send multiple transactions

---

### 2. Get Job Status

Check the status of a queued job.

**Endpoint**: `GET /api/v1/jobs/{jobId}`

**Response** (200 OK):
```json
{
  "jobId": "550e8400-e29b-41d4-a716-446655440000",
  "agentId": "agent-a1b2c3d4",
  "jobType": "send_money",
  "status": "SUCCESS",
  "attemptCount": 1,
  "createdAt": 1709023456000,
  "startedAt": 1709023457000,
  "completedAt": 1709023470000,
  "errorMessage": null,
  "hasResult": true
}
```

**Status Values**:
- `QUEUED` - Waiting to be picked up
- `RUNNING` - Currently executing
- `SUCCESS` - Completed successfully
- `FAILED` - Failed (no more retries)
- `TIMEOUT` - Execution timeout
- `EXPIRED` - Not picked up before 24 hours
- `CANCELLED` - Manually cancelled

---

### 3. Poll Job (Long Polling)

Wait for job completion with optional timeout.

**Endpoint**: `GET /api/v1/jobs/{jobId}/poll?timeout=5000`

**Query Parameters**:
- `timeout` (optional): Milliseconds to wait (default: 5000)

**Response** (200 OK - when complete):
```json
{
  "jobId": "550e8400-e29b-41d4-a716-446655440000",
  "agentId": "agent-a1b2c3d4",
  "jobType": "send_money",
  "status": "SUCCESS",
  "attemptCount": 1,
  "createdAt": 1709023456000,
  "startedAt": 1709023457000,
  "completedAt": 1709023470000,
  "errorMessage": null,
  "hasResult": true
}
```

---

### 4. List Agent's Jobs

Get all jobs submitted by the current agent.

**Endpoint**: `GET /api/v1/jobs?limit=50&status=SUCCESS`

**Query Parameters**:
- `limit` (optional): Maximum jobs to return (default: 50)
- `status` (optional): Filter by status (QUEUED, RUNNING, SUCCESS, FAILED, etc.)

**Response** (200 OK):
```json
{
  "jobId": "agent-a1b2c3d4",
  "jobs": [
    {
      "jobId": "550e8400-e29b-41d4-a716-446655440000",
      "agentId": "agent-a1b2c3d4",
      "jobType": "send_money",
      "status": "SUCCESS",
      ...
    }
  ],
  "count": 1
}
```

---

### 5. Get Job Result

Retrieve the result of a completed job.

**Endpoint**: `GET /api/v1/jobs/{jobId}/result`

**Response** (200 OK - if complete):
```json
{
  "jobId": "550e8400-e29b-41d4-a716-446655440000",
  "status": "SUCCESS",
  "result": {
    "txnId": "NPCI123456",
    "amount": "500",
    "recipient": "user@upi",
    "timestamp": 1709023470000
  },
  "error": null,
  "completedAt": 1709023470000
}
```

**Response** (202 Accepted - if still processing):
```json
{
  "status": "Job still processing",
  "jobId": "550e8400-e29b-41d4-a716-446655440000"
}
```

---

### 6. Cancel Job

Cancel a pending or running job.

**Endpoint**: `POST /api/v1/jobs/{jobId}/cancel`

**Response** (200 OK):
```json
{
  "success": true,
  "jobId": "550e8400-e29b-41d4-a716-446655440000",
  "status": "CANCELLED"
}
```

---

### 7. Admin: Get Queued Jobs

Retrieve all jobs waiting to be processed (admin endpoint).

**Endpoint**: `GET /api/v1/admin/jobs/queued?limit=10`

**Response** (200 OK):
```json
{
  "jobs": [
    {
      "jobId": "550e8400-e29b-41d4-a716-446655440000",
      "agentId": "agent-a1b2c3d4",
      ...
    }
  ],
  "count": 1
}
```

---

### 8. Admin: Get Stuck Jobs

Retrieve jobs stuck in processing (exceeded timeout).

**Endpoint**: `GET /api/v1/admin/jobs/stuck`

**Response** (200 OK):
```json
{
  "jobs": [
    {
      "jobId": "550e8400-e29b-41d4-a716-446655440000",
      "agentId": "agent-a1b2c3d4",
      "status": "RUNNING",
      "startedAt": 1709023457000,
      ...
    }
  ],
  "count": 1
}
```

---

### 9. Admin: Job Statistics

Get system-wide job statistics.

**Endpoint**: `GET /api/v1/admin/jobs/stats`

**Response** (200 OK):
```json
{
  "queued": 5,
  "running": 2,
  "succeeded": 1523,
  "failed": 47,
  "total": 1577
}
```

---

## Capabilities Reference

Agents declare capabilities to perform specific operations:

| Capability | Description |
|-----------|-------------|
| `can.check.balance` | Query account balance |
| `can.send.money` | Send money to UPI ID or mobile |
| `can.view.transactions` | View mini statement |
| `can.receive.money` | Accept incoming payments (future) |
| `can.manage.accounts` | Create/modify accounts (future) |
| `can.access.audit.log` | View audit trail |
| `can.manage.agents` | Register/update agents |
| `can.configure.device` | Configure PIN, bank details |

---

## Error Handling

All error responses follow this format:

```json
{
  "error": "error_code",
  "message": "Human-readable error message",
  "voiceResponse": "Voice synthesis message"
}
```

**Common HTTP Status Codes**:
- `200 OK` - Success
- `201 Created` - Resource created
- `202 Accepted` - Job queued
- `400 Bad Request` - Invalid request
- `401 Unauthorized` - Missing/invalid API key
- `403 Forbidden` - Agent lacks capability
- `404 Not Found` - Resource not found
- `429 Too Many Requests` - Rate limit exceeded
- `500 Internal Server Error` - Server error

---

## Rate Limiting

Each agent has a rate limit (default: 10 requests/minute, configurable).

When rate limited:
```json
{
  "error": "rate_limit_exceeded",
  "message": "Rate limit exceeded. Max 10 requests per minute.",
  "voiceResponse": "Too many requests. Please wait before trying again."
}
```

---

## Usage Examples

### Example 1: Register Agent

```bash
curl -X POST http://127.0.0.1:8099/api/v1/agents/register \
  -H "Content-Type: application/json" \
  -H "x-api-key: device-root-key" \
  -d '{
    "name": "My Payment Bot",
    "capabilities": ["can.check.balance", "can.send.money"],
    "maxRequestsPerMinute": 20
  }'
```

### Example 2: Send Money Async

```bash
# Create job
JOB_ID=$(curl -X POST http://127.0.0.1:8099/api/v1/jobs \
  -H "Content-Type: application/json" \
  -H "x-api-key: agent-key" \
  -d '{
    "jobType": "send_money",
    "payload": {
      "recipient": "user@okaxis",
      "amount": "500",
      "remarks": "payment"
    }
  }' | jq -r '.jobId')

# Poll for result
curl -s http://127.0.0.1:8099/api/v1/jobs/$JOB_ID/poll?timeout=10000 \
  -H "x-api-key: agent-key"
```

### Example 3: Get Job Result

```bash
curl http://127.0.0.1:8099/api/v1/jobs/550e8400-e29b-41d4-a716-446655440000/result \
  -H "x-api-key: agent-key"
```

---

## Webhook Notifications

When a webhook URL is provided during agent registration, USSDPay will POST job completion notifications:

**Webhook POST** (when job completes):
```json
{
  "event": "job.completed",
  "jobId": "550e8400-e29b-41d4-a716-446655440000",
  "agentId": "agent-a1b2c3d4",
  "status": "SUCCESS",
  "result": {
    "txnId": "NPCI123456",
    ...
  },
  "timestamp": 1709023470000,
  "signature": "hmac-sha256-hash"
}
```

The `signature` is computed as:
```
HMAC-SHA256(event_json, webhookSecret)
```

---

## Next Steps

- **Phase 2**: Webhook callbacks implementation
- **Phase 3**: Agent-to-agent messaging queue
- **Phase 4**: Comprehensive audit & compliance reports
- **Phase 5**: Multi-agent orchestration & ML readiness

