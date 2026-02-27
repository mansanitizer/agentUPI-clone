package com.ussdpay.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ussdpay.ui.theme.BluePrimary
import com.ussdpay.ui.theme.RedDanger
import com.ussdpay.ui.theme.USSDPayTheme
import com.ussdpay.ui.theme.GreenSuccess

data class ChatMessage(
    val id: String,
    val text: String,
    val isFromUser: Boolean,
    val timestamp: String,
    val details: String? = null
)

@Composable
fun HomeScreen(
    messages: List<ChatMessage>,
    onCheckBalanceClick: () -> Unit,
    onSendMoneyClick: () -> Unit,
    assistantStatus: String = "Online"
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(top = 16.dp),
    ) {
        // App Title
        Text(
            text = "AgentUPI",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            color = MaterialTheme.colorScheme.onBackground
        )
        
        // Top Action Cards
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            ActionCard(
                title = "Check Balance",
                subtitle = "Tap to ask your UPI balance",
                color = BluePrimary,
                modifier = Modifier.weight(1f),
                onClick = onCheckBalanceClick
            )
            ActionCard(
                title = "Send Money",
                subtitle = "Pay anyone via UPI or mobile",
                color = RedDanger,
                modifier = Modifier.weight(1f),
                onClick = onSendMoneyClick
            )
        }

        // Assistant Status
        Row(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(if (assistantStatus == "Online") GreenSuccess else Color.Gray, RoundedCornerShape(percent = 50))
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "UPI Assistant",
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = assistantStatus,
                fontSize = 12.sp,
                color = if (assistantStatus == "Online") GreenSuccess else Color.Gray
            )
        }

        // Chat Log
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 16.dp)
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 80.dp) // space for input bar if added later
            ) {
                items(messages) { message ->
                    ChatBubble(message = message)
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }
}

@Composable
fun ActionCard(
    title: String,
    subtitle: String,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = modifier.aspectRatio(1f),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = color)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Placeholder for Icon
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .background(Color.White.copy(alpha = 0.2f), RoundedCornerShape(percent = 50)),
                contentAlignment = Alignment.Center
            ) {
                Text(if (title.contains("Balance")) "₹" else "↗", color = Color.White)
            }
            
            Column {
                Text(
                    text = title,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    color = Color.White.copy(alpha = 0.8f),
                    fontSize = 12.sp,
                    lineHeight = 14.sp
                )
            }
        }
    }
}

@Composable
fun ChatBubble(message: ChatMessage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.isFromUser) Arrangement.End else Arrangement.Start
    ) {
        Card(
            shape = RoundedCornerShape(
                topStart = 16.dp, 
                topEnd = 16.dp, 
                bottomStart = if (message.isFromUser) 16.dp else 0.dp, 
                bottomEnd = if (message.isFromUser) 0.dp else 16.dp
            ),
            colors = CardDefaults.cardColors(
                containerColor = if (message.isFromUser) BluePrimary else MaterialTheme.colorScheme.surfaceVariant
            ),
            modifier = Modifier.widthIn(max = 300.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                if (message.details != null && !message.isFromUser) {
                     // Check if it's a balance or a status 
                     if (message.details.contains("₹")) {
                         Text(
                             text = "✓ Balance Retrieved", 
                             color = GreenSuccess, 
                             fontSize = 12.sp,
                             fontWeight = FontWeight.Bold
                         )
                         Spacer(modifier = Modifier.height(4.dp))
                         Text(
                             text = message.details, 
                             fontSize = 24.sp, 
                             fontWeight = FontWeight.Bold,
                             color = MaterialTheme.colorScheme.onSurface
                         )
                         Spacer(modifier = Modifier.height(4.dp))
                     }
                }
                Text(
                    text = message.text,
                    color = if (message.isFromUser) Color.White else MaterialTheme.colorScheme.onSurface,
                    fontSize = 14.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = message.timestamp,
                    color = if (message.isFromUser) Color.White.copy(alpha = 0.7f) else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 10.sp,
                    modifier = Modifier.align(Alignment.End)
                )
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
fun HomeScreenPreview() {
    USSDPayTheme {
        HomeScreen(
            messages = listOf(
                ChatMessage("1", "Hi! I'm your UPI assistant. I can help you check balance, send money, or view statements.", false, "9:40 AM"),
                ChatMessage("2", "Check my balance", true, "9:41 AM"),
                ChatMessage("3", "Sure! Dialing *99#...", false, "9:41 AM"),
                ChatMessage("4", "SBI ••••4521", false, "9:42 AM", details = "₹ 12,450.75")
            ),
            onCheckBalanceClick = {},
            onSendMoneyClick = {}
        )
    }
}
