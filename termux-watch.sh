#!/bin/bash

# Configuration
SOURCE_DIR="/sdcard/ussdpay_updates"
PROJECT_DIR="$HOME/upi-https-backend"
CHECK_INTERVAL=2

echo "👀 USSDPay Termux Watcher Started..."
echo "📂 Project: $PROJECT_DIR"
echo "📂 Source:  $SOURCE_DIR"

# Ensure project directory exists
mkdir -p "$PROJECT_DIR"

while true; do
    # Check if files in SOURCE_DIR are newer than files in PROJECT_DIR
    updated=false
    
    for file in "$SOURCE_DIR"/*; do
        filename=$(basename "$file")
        if [ -f "$file" ]; then
            if [ ! -f "$PROJECT_DIR/$filename" ] || [ "$file" -nt "$PROJECT_DIR/$filename" ]; then
                echo "✨ Change detected in $filename. Syncing and restarting..."
                cp "$file" "$PROJECT_DIR/"
                updated=true
            fi
        fi
    done

    if [ "$updated" = true ]; then
        cd "$PROJECT_DIR"
        bash setup-upi-api.sh
        echo "✅ Deployment complete. Watching for next change..."
    fi

    sleep $CHECK_INTERVAL
done
