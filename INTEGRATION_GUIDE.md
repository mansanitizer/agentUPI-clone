# Integration Guide: Adding Agent & Job Queue Support to ApiServer

This guide shows how to integrate the Phase 1 agent infrastructure into the existing `ApiServer`.

## Step 1: Update AppDatabase

**Status**: ✅ Already done in `AppDatabase.kt`

```kotlin
@Database(
    entities = [
        TransactionRecord::class,
        ApiKeyEntity::class,
        AgentEntity::class,      // NEW
        JobEntity::class         // NEW
    ],
    version = 2,  // Bumped from 1
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun transactionDao(): TransactionDao
    abstract fun apiKeyDao(): ApiKeyDao
    abstract fun agentDao(): AgentDao        // NEW
    abstract fun jobDao(): JobDao            // NEW
}
```

## Step 2: Initialize DAOs in ApiServer Constructor

Modify your `ApiServer` initialization to accept the new DAOs:

```kotlin
class ApiServer(
    private val engine: UssdPayEngine,
    private val secureStorage: SecureStorage,
    private val apiKeyDao: ApiKeyDao,
    private val transactionDao: TransactionDao,
    private val agentDao: AgentDao,         // NEW
    private val jobDao: JobDao,             // NEW
    private val port: Int = 8099
) {
    // ... existing code ...
}
```

## Step 3: Register Agent & Job Routes in ApiServer

In your `Application.configureRoutes()` function, add these lines:

```kotlin
private fun Application.configureRoutes() {
    routing {
        // ... existing routes ...

        // NEW: Agent Management Routes
        with(AgentManagementRoutes(agentDao)) {
            configureAgentRoutes()
        }

        // NEW: Job Queue Routes
        with(JobManagementRoutes(jobDao, agentDao)) {
            configureJobRoutes()
        }

        // ... rest of existing routes ...
    }
}
```

## Step 4: Update API Key Middleware

Enhance the existing `verifyApiKey()` function to check agent status:

```kotlin
private suspend fun verifyApiKey(call: ApplicationCall) {
    // Skip auth for health and local status for now
    if (call.request.path().startsWith("/health") ||
        call.request.path().startsWith("/api/v1/device/status")) {
        return
    }

    val providedKey = call.request.header("x-api-key")

    if (providedKey == null) {
        throw SecurityException("Missing x-api-key header")
    }

    // Check if this is an agent API key
    val agentKeyHash = hashApiKey(providedKey)
    val agent = agentDao.getAgentByApiKey(agentKeyHash)

    if (agent != null) {
        // Agent API key - verify active status
        if (!agent.isActive) {
            throw SecurityException("Agent is inactive")
        }

        // Update last seen
        agentDao.updateLastSeen(agent.agentId)

        // Attach agent context to call
        call.attributes.put(KEY_AGENT_CONTEXT,
            AgentContext(
                agentId = agent.agentId,
                agent = agent,
                capabilities = CapabilityHelper.deserialize(agent.capabilities)
            )
        )
        return
    }

    // Fall back to existing API key validation
    val defaultSecret = secureStorage.getApiSecret()
    if (defaultSecret != null && providedKey == defaultSecret) {
        // System/device context (all capabilities)
        call.attributes.put(KEY_AGENT_CONTEXT, AgentContext.SYSTEM)
        return
    }

    // Check legacy API keys in sqlite
    val keyRecord = apiKeyDao.getApiKeyByHash(providedKey)
    if (keyRecord == null) {
        throw SecurityException("Invalid API Key")
    }

    apiKeyDao.updateApiKey(keyRecord.copy(lastUsedAt = System.currentTimeMillis()))
}
```

## Step 5: Update Rate Limiting

Enhance rate limiting to be per-agent:

```kotlin
private fun checkRateLimit(ip: String, agentContext: AgentContext? = null) {
    val limitKey = if (agentContext?.agentId != null) {
        "agent:${agentContext.agentId}"  // Per-agent limit
    } else {
        "ip:$ip"  // Per-IP limit
    }

    val maxRequests = agentContext?.agent?.maxRequestsPerMinute ?: 10

    val now = System.currentTimeMillis()
    val oneMinuteAgo = now - 60_000
    val requests = requestCounts.getOrPut(limitKey) { mutableListOf() }
    requests.removeAll { it < oneMinuteAgo }

    if (requests.size >= maxRequests) {
        throw RateLimitException("Rate limit exceeded. Max $maxRequests requests per minute.")
    }
    requests.add(now)
}
```

## Step 6: Add Capability Enforcement (Optional for Phase 1)

For operations that require specific capabilities, add authorization checks:

```kotlin
get("/api/v1/account/balance") {
    val ip = call.request.local.remoteAddress
    val agentContext = call.attributes[KEY_AGENT_CONTEXT] as? AgentContext

    // Require capability for agent access
    if (agentContext?.isAuthenticated == true) {
        if (!agentContext.hasCapability(AgentCapability.CAN_CHECK_BALANCE)) {
            call.respond(HttpStatusCode.Forbidden, ErrorResponse(
                error = "insufficient_permissions",
                message = "Agent lacks can.check.balance capability",
                voiceResponse = "You don't have permission to check balance."
            ))
            return@get
        }
    }

    audit(ip, "GET", "/api/v1/account/balance", agentId = agentContext?.agentId)
    // ... rest of endpoint ...
}
```

## Step 7: Update Audit Logging

Enhance the audit log to include agent information:

```kotlin
private fun audit(
    ip: String,
    method: String,
    path: String,
    details: String = "",
    agentId: String? = null
) {
    val entry = AuditEntry(
        ip = ip,
        method = method,
        path = path,
        details = details,
        agentId = agentId,  // NEW
        timestamp = System.currentTimeMillis()
    )
    auditLog.add(entry)
    Timber.d("AUDIT: $entry")
}
```

## Step 8: Update Your MainActivity/Service Initialization

When initializing ApiServer, pass the new DAOs:

```kotlin
val database = Room.databaseBuilder(
    context,
    AppDatabase::class.java,
    "ussdpay_db"
).build()

val apiServer = ApiServer(
    engine = ussdPayEngine,
    secureStorage = secureStorage,
    apiKeyDao = database.apiKeyDao(),
    transactionDao = database.transactionDao(),
    agentDao = database.agentDao(),        // NEW
    jobDao = database.jobDao()             // NEW
)

apiServer.start()
```

## Backward Compatibility

✅ **All existing endpoints remain unchanged**:
- `/health`
- `/api/v1/device/status`
- `/api/v1/setup/pin`
- `/api/v1/setup/bank`
- `/api/v1/account/balance`
- `/api/v1/pay/send`
- `/api/v1/account/statement`
- `/api/v1/keys`
- `/api/v1/audit`
- `/api/v1/engine/state`

✨ **New endpoints added**:
- `/api/v1/agents/*`
- `/api/v1/jobs/*`
- `/api/v1/admin/jobs/*`

## Testing the Integration

### 1. Register an Agent

```bash
curl -X POST http://127.0.0.1:8099/api/v1/agents/register \
  -H "Content-Type: application/json" \
  -H "x-api-key: device-root-key" \
  -d '{
    "name": "Test Agent",
    "capabilities": ["can.check.balance", "can.send.money"]
  }'
```

Save the returned `apiKey`.

### 2. Create a Job with Agent Key

```bash
curl -X POST http://127.0.0.1:8099/api/v1/jobs \
  -H "Content-Type: application/json" \
  -H "x-api-key: YOUR_AGENT_KEY_HERE" \
  -d '{
    "jobType": "balance_check",
    "payload": {}
  }'
```

### 3. Check Job Status

```bash
curl http://127.0.0.1:8099/api/v1/jobs/RETURNED_JOB_ID \
  -H "x-api-key: YOUR_AGENT_KEY_HERE"
```

## Troubleshooting

### Database Migration Fails

**Issue**: Room can't migrate from version 1 to 2

**Solution**: Implement migration or clear app data on first run:
```kotlin
Room.databaseBuilder(context, AppDatabase::class.java, "ussdpay_db")
    .fallbackToDestructiveMigration()  // For development only!
    .build()
```

### Agent Key Not Working

**Issue**: Agent API key returns "Invalid API Key"

**Solution**: Verify:
1. Agent was registered successfully
2. Using the exact API key returned (not hashed version)
3. Agent `isActive` is true

### Duplicate Imports

**Issue**: Conflicting imports from different packages

**Solution**: Ensure you import from correct packages:
```kotlin
import com.ussdpay.data.AgentEntity
import com.ussdpay.data.AgentDao
import com.ussdpay.data.AgentCapability
import com.ussdpay.api.AgentContext
import com.ussdpay.api.AgentManagementRoutes
import com.ussdpay.api.KEY_AGENT_CONTEXT
```

## Next Phase

After Phase 1 integration is complete and tested:

1. **Phase 2**: Implement Job Executor
   - Background service to pick up queued jobs
   - Call UssdPayEngine for each job
   - Store results and retry failed jobs

2. **Phase 3**: Webhook Notifications
   - Notify agents when jobs complete
   - HMAC signing for security

3. **Phase 4**: Enhanced Audit Trail
   - Track agent actions
   - Generate compliance reports

---

**Questions?** Check `AGENT_API_DOCUMENTATION.md` for API details.
