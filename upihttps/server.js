const express = require('express');
const https = require('https');
const http = require('http');
const fs = require('fs');
const { execSync } = require('child_process');

// Fallback for fetch if not available (Older Node version in Termux)
let fetch;
if (typeof global.fetch === 'undefined') {
    try {
        fetch = require('node-fetch');
    } catch (e) {
        console.warn('node-fetch not found, trying built-in fetch or polyfill...');
        fetch = global.fetch;
    }
} else {
    fetch = global.fetch;
}

const app = express();
app.use(express.json());

const PORT = process.env.PORT || 3000;
const API_KEY = process.env.API_KEY || 'qeVbODRaOPMSFRbGthQYmMGUDnhWlJEmaYiaYyTlwVnYHOtusPoAIMLbsZnyvotd';
const USSDPAY_URL = process.env.USSDPAY_URL || 'http://127.0.0.1:8099';
const USE_HTTPS = process.env.USE_HTTPS !== 'false';

// Security Middleware: Enforce API Key
function verifyApiKey(req, res, next) {
    const providedKey = req.headers['x-api-key'];
    if (!providedKey || providedKey !== API_KEY) {
        return res.status(401).json({
            error: 'Unauthorized',
            voiceResponse: 'Authentication failed. Please check your API key.'
        });
    }
    next();
}

app.use(verifyApiKey);

// A simple utility to format currency for text-to-speech
function formatCurrency(amountStr) {
    if (!amountStr) return 'zero rupees';
    return amountStr.toString() + ' rupees';
}

// Helper to try multiple URLs
async function fetchWithFallback(endpoints) {
    let lastError;
    for (const url of endpoints) {
        try {
            console.log(`Attempting fetch: ${url}`);
            const response = await fetch(url, { timeout: 3000 });
            return await response.json();
        } catch (e) {
            console.error(`Failed: ${url} - ${e.message}`);
            lastError = e;
        }
    }
    throw lastError;
}

// 1. Check Balance
app.get('/api/balance', async (req, res) => {
    try {
        const endpoints = [
            `${USSDPAY_URL}/api/v1/account/balance`,
            `http://localhost:8099/api/v1/account/balance`,
            `http://192.168.1.12:8099/api/v1/account/balance`
        ];

        const data = await fetchWithFallback(endpoints);

        if (data.success) {
            res.json({
                ...data,
                voiceResponse: `Your account balance is ${formatCurrency(data.balance)}.`
            });
        } else {
            res.status(400).json({
                ...data,
                voiceResponse: `Failed to check balance. ${data.message || data.error}`
            });
        }
    } catch (error) {
        console.error('Fetch error (balance):', error);
        res.status(500).json({
            error: 'Server error',
            message: error.message,
            voiceResponse: 'Sorry, the UPI engine is not responding.'
        });
    }
});

// 2. Send Money
app.post('/api/pay', async (req, res) => {
    try {
        const { recipient, amount, remarks } = req.body;
        const endpoints = [
            `${USSDPAY_URL}/api/v1/pay/send`,
            `http://localhost:8099/api/v1/pay/send`,
            `http://192.168.1.12:8099/api/v1/pay/send`
        ];

        // This is simplified as POST needs body
        let data;
        let success = false;
        for (const url of endpoints) {
            try {
                const response = await fetch(url, {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ recipient, amount, remarks }),
                    timeout: 5000
                });
                data = await response.json();
                success = true;
                break;
            } catch (e) { console.error(`Failed ${url}: ${e.message}`); }
        }

        if (success && data.success) {
            res.json({
                ...data,
                voiceResponse: `Successfully sent ${formatCurrency(amount)} to ${recipient}.`
            });
        } else {
            res.status(400).json({
                ...data,
                voiceResponse: `Payment failed. ${data ? (data.message || data.error) : 'Engine unreachable'}`
            });
        }
    } catch (error) {
        console.error('Fetch error (pay):', error);
        res.status(500).json({
            error: 'Server error',
            message: error.message,
            voiceResponse: 'Sorry, could not process the payment because the UPI engine is not responding.'
        });
    }
});

// 3. Mini Statement
app.get('/api/statement', async (req, res) => {
    try {
        const endpoints = [
            `${USSDPAY_URL}/api/v1/account/statement`,
            `http://localhost:8099/api/v1/account/statement`
        ];
        const data = await fetchWithFallback(endpoints);

        if (data.success) {
            let voiceResponse = 'Your recent transactions are: ';
            data.lines.forEach((line, index) => {
                voiceResponse += `Transaction ${index + 1}: ${line}. `;
            });
            res.json({
                ...data,
                voiceResponse
            });
        } else {
            res.status(400).json({
                ...data,
                voiceResponse: `Failed to get statement. ${data.message || data.error}`
            });
        }
    } catch (error) {
        res.status(500).json({ error: 'Server error', message: error.message });
    }
});

// 4. Device Status
app.get('/api/status', async (req, res) => {
    try {
        const endpoints = [
            `${USSDPAY_URL}/api/v1/device/status`,
            `http://localhost:8099/api/v1/device/status`
        ];
        const data = await fetchWithFallback(endpoints);

        let publicUrl = null;
        try {
            if (fs.existsSync('tunnel_url.txt')) {
                publicUrl = fs.readFileSync('tunnel_url.txt', 'utf8').trim();
            }
        } catch (e) { }

        const pinStatus = data.pinConfigured ? 'configured' : 'not configured';
        let stateMessage = `UPI Engine is ${data.ussdEngineState}.`;

        res.json({
            ...data,
            publicUrl: publicUrl,
            voiceResponse: `${stateMessage} Your UPI PIN is ${pinStatus}.`
        });
    } catch (error) {
        res.status(500).json({ error: 'Server error', message: error.message });
    }
});

app.get('/', async (req, res) => {
    res.send('<h1>USSDPay Core Active</h1>');
});

const server = http.createServer(app);
server.listen(PORT, () => {
    console.log(`🔓 UPI API running on http://localhost:${PORT}`);
});
