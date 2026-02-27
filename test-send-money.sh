#!/bin/bash

# Configuration
API_URL="http://192.168.1.12:8099/api/v1/pay/send"
RECIPIENT="7378666101" # ASHAR RAI MUJEEB
AMOUNT="1"
REMARKS="bash-test"

echo "----------------------------------------"
echo "💸  USSDPay API Test Script  💸"
echo "----------------------------------------"
echo "Environment: Local Network"
echo "Recipient:   $RECIPIENT"
echo "Amount:      ₹$AMOUNT"
echo "Remarks:     $REMARKS"
echo "----------------------------------------"

echo "Calling API Endpoint..."
echo ""

# Make the POST request
response=$(curl -s -w "\nHTTP_STATUS:%{http_code}" -X POST "$API_URL" \
     -H "Content-Type: application/json" \
     -d "{\"recipient\": \"$RECIPIENT\", \"amount\": \"$AMOUNT\", \"remarks\": \"$REMARKS\"}")

# Extract body and status code
HTTP_BODY=$(echo "$response" | sed -e '$ d')
HTTP_STATUS=$(echo "$response" | tail -n1 | cut -d':' -f2)

# Print Response
echo "Response Code: $HTTP_STATUS"
echo "Response Body:"
echo "$HTTP_BODY" | jq '.' || echo "$HTTP_BODY"

echo ""
if [ "$HTTP_STATUS" -eq 200 ]; then
  echo "✅ Test Completed Successfully!"
else
  echo "❌ Test Failed! Please check the backend service."
fi
