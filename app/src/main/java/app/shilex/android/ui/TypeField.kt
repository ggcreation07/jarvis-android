package app.shilex.android.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import app.shilex.android.Branding
import androidx.compose.ui.unit.dp
import app.shilex.android.local.LocalTurn

/**
 * Home's "Type to JARVIS": typed words take the same path as speech: phone commands run on the
 * phone (offline too, several in one line), everything else goes to Gemini. The reply is spoken.
 */
@Composable
fun TypeField(modifier: Modifier = Modifier, assistantName: String = Branding.ASSISTANT_NAME) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    val send = {
        val typed = text.trim()
        if (typed.isNotEmpty()) {
            LocalTurn.get(context).typed(typed)
            text = ""
        }
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        placeholder = { Text("Type to $assistantName…") },
        singleLine = true,
        shape = RoundedCornerShape(24.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { send() }),
        trailingIcon = {
            if (text.isNotBlank()) {
                IconButton(
                    onClick = send,
                    modifier = Modifier.testTag("send_chat_button"),
                ) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send") }
            }
        },
        modifier = modifier.testTag("type_chat_input"),
    )
}
