#!/bin/bash

# Configuration
PROJECT_DIR="$HOME/upi-https-backend"
DEFAULT_API_KEY='qeVbODRaOPMSFRbGthQYmMGUDnhWlJEmaYiaYyTlwVnYHOtusPoAIMLbsZnyvotd'
PORT=3000

echo "🚀 Starting Termux UPI API Automated Setup..."

# 1. Sanity: Stop any existing Node.js processes for upihttps
echo "🛑 Sanity Check: Stopping any existing Node.js or Cloudflared processes..."
pkill -f "node server.js" || true
pkill -f "cloudflared" || true
sleep 1

# 2. Prevent Android from sleeping on Termux
if command -v termux-wake-lock &> /dev/null; then
    termux-wake-lock
    echo "✅ Wakelock acquired (Prevents Termux from sleeping)."
fi

# 3. Update and Install Missing Packages non-interactively
echo "🔄 Ensuring dependencies are installed (Node.js, OpenSSL, cloudflared)..."
if command -v pkg &> /dev/null; then
    pkg update -y && pkg upgrade -y
    pkg install -y nodejs openssl cloudflared
fi

# 4. Create Server Directory and move files
mkdir -p "$PROJECT_DIR"
cd "$PROJECT_DIR"

# 4. Create Server Directory and move files
mkdir -p "$PROJECT_DIR"
cd "$PROJECT_DIR"

# 5. Install Node modules
echo "📦 Installing npm dependencies (express, node-fetch)..."
npm install express node-fetch --silent

# 6. Start Cloudflare Tunnel
echo "🌐 Starting Cloudflare Tunnel..."
rm -f tunnel.log tunnel_url.txt
nohup cloudflared tunnel --url http://127.0.0.1:$PORT > tunnel.log 2>&1 &

# Wait for URL to be generated (up to 30 seconds)
echo "⏳ Waiting for public URL..."
for i in {1..15}; do
    PUBLIC_URL=$(grep -o 'https://[a-zA-Z0-9-]\+\.trycloudflare\.com' tunnel.log | head -n 1)
    if [ -n "$PUBLIC_URL" ]; then
        echo "$PUBLIC_URL" > tunnel_url.txt
        echo "✅ Public API URL: $PUBLIC_URL"
        break
    fi
    sleep 2
done

# 7. Start the Node Server in the background with persistent logging
echo "🟢 Starting Node API Server on port $PORT..."
export API_KEY=$DEFAULT_API_KEY
export PORT=$PORT
export USE_HTTPS=false
export NODE_ENV=production

# Clear old logs
rm -f server.log

# Use nohup to keep it open even after terminal closes
# Using 'while' loop to automatically restart if it crashes (Heartbeat)
nohup sh -c "until node server.js; do echo 'Server crashed, restarting...' >> server.log; sleep 1; done" > server.log 2>&1 &

echo "======================================================"
echo "🎉 SETUP COMPLETE & PERSISTENT!"
echo ""
echo "🔗 Local Endpoint:  http://localhost:$PORT"
if [ -f tunnel_url.txt ]; then
    echo "🌐 Public Endpoint: $(cat tunnel_url.txt)"
fi
echo "🔑 Your API Key:    $API_KEY"
echo "📜 Monitoring Logs: tail -f $PROJECT_DIR/server.log"
echo ""
echo "💡 The server is now running in the background."
echo "   Access the dashboard at the Public Endpoint URL."
echo "======================================================"
