# AgentPay Analysis & Enhancement Plan

## Current Architecture Overview

### 1. **Unified Ktor Backend** (✅ IMPLEMENTED)
- **ApiServer.kt**: Embedded HTTP server running on port 8099
- **Key Components**:
  - REST API with Ktor framework
  - API key authentication (x-api-key header)
  - Rate limiting (10 requests/min per IP)
  - CORS enabled for development
  - Voice response formatting for speech synthesis

### 2. **USSD Engine** (✅ IMPLEMENTED)
- **UssdPayEngine.kt**: Core USSD automation engine
- **Features**:
  - Fully automated *99# UPI flows (no permission prompts)
  - Coroutine-based, non-blocking operations
  - Flows: Balance check, Send Money (VPA/Mobile), Mini Statement
  - PIN automation with secure storage
  - Response parsing and state tracking
  - Progress listener for real-time updates

### 3. **Android-Native Cloudflared Tunnel** (✅ IMPLEMENTED)
- **CloudflaredService.kt**: Background tunnel management
- **Features**:
  - ARM64 binary download (offline-first)
  - TinyProxy for DNS resolution bypass
  - Automatic tunnel URL parsing
  - HTTP/2 protocol support
  - Integration with accessibility service

### 4. **Secure Data Storage** (✅ IMPLEMENTED)
- **Room SQLite Database**:
  - ApiKeyEntity & ApiKeyDao: Secure API key management
  - TransactionRecord & TransactionDao: Transaction logging
  - AppDatabase: Central database configuration
  - SecureStorage: SharedPreferences wrapper for sensitive data

### 5. **UI Components** (Jetpack Compose)
- **HomeScreen.kt**: Main display + tunnel URL display
- **SendMoneyOverlay.kt**: Payment UX
- **PinScreen.kt**: PIN entry
- **SettingsOverlay.kt**: Configuration
- **AccessibilityBanner.kt**: Service status indicator

---

## API Endpoints Summary

### Public Endpoints (No Auth Required)
- `GET /health` - Server health check
- `GET /api/v1/device/status` - Device state & PIN status

### Protected Endpoints (x-api-key required)
| Method | Endpoint | Purpose |
|--------|----------|---------|
| POST | `/api/v1/setup/pin` | Configure UPI PIN |
| POST | `/api/v1/setup/bank` | Configure bank details |
| GET | `/api/v1/account/balance` | Check account balance |
| POST | `/api/v1/pay/send` | Send money (VPA/Mobile) |
| GET | `/api/v1/account/statement` | Mini statement |
| GET | `/api/v1/keys` | List API keys |
| POST | `/api/v1/keys` | Create new API key |
| GET | `/api/v1/audit` | View audit log |
| GET | `/api/v1/engine/state` | Check USSD engine state |

---

## AgentPay Enhancement Opportunities

### Phase 1: Agent Integration Layer
**Goal**: Enable autonomous agent orchestration

1. **Agent Registration & Management**
   - Endpoint: `POST /api/v1/agents/register`
   - Allow multiple agents to register with separate API keys
   - Track agent identity, capabilities, permissions

2. **Agent Capability Declarations**
   - Declare: "can_check_balance", "can_send_money", "can_view_transactions"
   - Enforce granular permissions per agent
   - Rate limit per agent, not just per IP

3. **Webhook Callbacks for Agents**
   - `POST /api/v1/webhooks/register` - Agent provides callback URL
   - Transaction completion notifications
   - Error/failure notifications
   - Keep-alive pings

### Phase 2: Async Job Queue
**Goal**: Enable job queuing for agents

1. **Job Management**
   - Endpoint: `POST /api/v1/jobs/create` - Queue an operation
   - Endpoint: `GET /api/v1/jobs/{jobId}` - Poll job status
   - Endpoint: `GET /api/v1/jobs?status=pending` - List pending jobs

2. **Job Lifecycle**
   - States: QUEUED → RUNNING → SUCCESS/FAILED/TIMEOUT
   - Retry logic with exponential backoff
   - Job expiration after 24 hours
   - Webhook notifications on state changes

3. **Job Types**
   - `balance_check` - Check account balance
   - `send_money` - Send money (VPA/Mobile)
   - `get_statement` - Fetch mini statement
   - `batch_send` - Multiple transactions in sequence

### Phase 3: Agent Communication Protocol
**Goal**: Enable agent-to-agent and agent-to-device messaging

1. **Message Queue**
   - Endpoint: `POST /api/v1/agents/{agentId}/send`
   - Store messages for offline agents
   - Message expiry (48 hours)

2. **Polling Mechanism**
   - Endpoint: `GET /api/v1/agents/{agentId}/messages?since=<timestamp>`
   - Get new messages since last poll
   - Automatic cleanup of old messages

3. **Broadcast Channel**
   - Endpoint: `POST /api/v1/broadcast` - Announce to all agents
   - Use cases: Device offline, USSD rate limit reached, etc.

### Phase 4: Audit & Compliance
**Goal**: Enhanced audit trail for agent actions

1. **Detailed Audit Logging**
   - Agent identity + action
   - Timestamp + IP address
   - Request/response hashes
   - User (owner) association

2. **Compliance Reports**
   - Endpoint: `GET /api/v1/reports/transaction-summary` - By agent/date
   - Endpoint: `GET /api/v1/reports/agent-activity` - Agent performance
   - Export to CSV/JSON

### Phase 5: Advanced Agent Features
**Goal**: Intelligent agent orchestration

1. **Agent Collaboration**
   - Multiple agents can work together on complex flows
   - Coordinator agent for orchestration
   - Shared state management

2. **Conditional Execution**
   - If balance > ₹5000, send money
   - Retry on specific error codes
   - Fallback to alternative recipient

3. **Machine Learning Readiness**
   - Structured request/response logging
   - Pattern detection for anomalies
   - Recommendation engine for optimal flows

---

## Implementation Priority

### High Priority (Core Agent Support)
1. ✅ Agent registration & API key management (already exists)
2. Agent capability declarations
3. Basic job queue
4. Enhanced audit logging with agent tracking

### Medium Priority (Agent Experience)
1. Webhook callbacks
2. Message queue for agent communication
3. Job polling API
4. Retry logic & exponential backoff

### Low Priority (Advanced Features)
1. Agent collaboration framework
2. Conditional execution
3. ML-ready data structures
4. Batch operations

---

## Technical Considerations

### Security
- ✅ API key validation per request
- ✅ Rate limiting by IP (consider per-agent rate limiting)
- ⚠️ Need: Agent capability enforcement before execution
- ⚠️ Need: Request signing for webhook callbacks
- ⚠️ Need: Encryption for sensitive data in transit

### Performance
- ✅ Ktor's async/NIO pipeline
- ✅ Room database indexing
- ⚠️ Need: Job queue database schema optimization
- ⚠️ Need: Message archival strategy (cleanup old data)

### Reliability
- ✅ Structured exception handling
- ✅ Transaction logging
- ⚠️ Need: Job persistence across restarts
- ⚠️ Need: Idempotency keys to prevent duplicate executions
- ⚠️ Need: Timeout handling for long-running jobs

### Observability
- ✅ Timber logging throughout
- ✅ Audit trail for requests
- ⚠️ Need: Agent-specific metrics
- ⚠️ Need: Performance dashboards
- ⚠️ Need: Error alerting

---

## Next Steps

1. **Start Phase 1**: Enhance agent registration with capability declarations
2. **Add job queue infrastructure**: Database schema + API endpoints
3. **Implement job executor**: Background job runner with retry logic
4. **Add webhook support**: Enable agent notifications
5. **Create agent SDK**: Helper library for agent developers

