package com.tgmx.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = SecureSessionStore(this)
        val api = TgmApi(BuildConfig.TGMX_API_BASE_URL)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF67D5C2), secondary = Color(0xFF8C9EFF),
                background = Color(0xFF0B1018), surface = Color(0xFF151D29)
            )) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    TgmApp(api, store)
                }
            }
        }
    }
}

@Composable
private fun TgmApp(api: TgmApi, store: SecureSessionStore) {
    var phone by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var activationCode by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var token by remember { mutableStateOf<String?>(store.read()) }
    var user by remember { mutableStateOf<TgmUser?>(null) }
    var activating by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(token) {
        val current = token ?: return@LaunchedEffect
        busy = true
        try {
            user = withContext(Dispatchers.IO) { api.me(current) }
            error = null
        } catch (e: Exception) {
            store.clear()
            token = null
            user = null
            error = e.message ?: "نشست قبلی معتبر نیست؛ دوباره وارد شو."
        } finally { busy = false }
    }

    Surface(Modifier.fillMaxSize(), color = Color(0xFF0B1018)) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            if (busy && user == null && token != null) CircularProgressIndicator()
            else if (user != null) ProfileScreen(user!!, onSignOut = {
                store.clear(); token = null; user = null; password = ""; error = null
            })
            else AuthScreen(
                activating = activating,
                onModeChange = { activating = it; error = null },
                phone = phone, onPhoneChange = { phone = it },
                displayName = displayName, onDisplayNameChange = { displayName = it },
                activationCode = activationCode, onActivationCodeChange = { activationCode = it },
                password = password, onPasswordChange = { password = it },
                busy = busy, error = error,
                onSubmit = {
                    error = null
                    busy = true
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                if (activating) api.activate(phone, activationCode, password, displayName)
                                else api.login(phone, password)
                            }
                            store.save(result.first)
                            user = result.second
                            token = result.first
                        } catch (e: Exception) {
                            error = e.message ?: "درخواست انجام نشد."
                        } finally { busy = false }
                    }
                }
            )
        }
    }
}

@Composable
private fun AuthScreen(
    activating: Boolean, onModeChange: (Boolean) -> Unit,
    phone: String, onPhoneChange: (String) -> Unit,
    displayName: String, onDisplayNameChange: (String) -> Unit,
    activationCode: String, onActivationCodeChange: (String) -> Unit,
    password: String, onPasswordChange: (String) -> Unit,
    busy: Boolean, error: String?, onSubmit: () -> Unit
) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.Center) {
        Text("TGMX", color = Color(0xFF67D5C2), fontSize = 34.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.height(8.dp))
        Text("پیام‌رسان مستقل شما", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(if (activating) "حسابی که مدیر برایت ساخته فعال کن." else "با حساب TGMX خود وارد شو.",
            color = Color(0xFF9BA9BA), fontSize = 14.sp)
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !activating, onClick = { onModeChange(false) }, label = { Text("ورود") })
            FilterChip(selected = activating, onClick = { onModeChange(true) }, label = { Text("فعال‌سازی حساب") })
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(phone, onPhoneChange, Modifier.fillMaxWidth(),
            label = { Text("شماره تلفن با کد کشور") }, placeholder = { Text("+98912...") },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
        if (activating) {
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(displayName, onDisplayNameChange, Modifier.fillMaxWidth(),
                label = { Text("نام نمایشی (اختیاری)") }, singleLine = true)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(activationCode, onActivationCodeChange, Modifier.fillMaxWidth(),
                label = { Text("کد فعال‌سازی یک‌بارمصرف") }, singleLine = true)
        }
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(password, onPasswordChange, Modifier.fillMaxWidth(),
            label = { Text(if (activating) "ساخت رمز عبور (حداقل ۱۰ کاراکتر)" else "رمز عبور") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        if (error != null) {
            Spacer(Modifier.height(12.dp))
            Text(error, color = Color(0xFFFF8D8D), fontSize = 13.sp)
        }
        Spacer(Modifier.height(18.dp))
        Button(onClick = onSubmit,
            enabled = !busy && phone.isNotBlank() && password.length >= 10 &&
                (!activating || activationCode.length >= 20),
            modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF67D5C2),
                contentColor = Color(0xFF071411))) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Text(if (activating) "فعال‌سازی و ورود" else "ورود به TGMX", fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(18.dp))
        Text("اتصال امن به سرور اختصاصی TGMX", color = Color(0xFF718096), fontSize = 12.sp)
    }
}

@Composable
private fun ProfileScreen(user: TgmUser, onSignOut: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start) {
        Text("TGMX", color = Color(0xFF67D5C2), fontSize = 30.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.height(24.dp))
        Text("حساب کاربری", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(18.dp))
        Surface(Modifier.fillMaxWidth(), color = Color(0xFF151D29), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(20.dp)) {
                Text(user.displayName.ifBlank { "کاربر TGMX" }, color = Color.White,
                    fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Text(user.phone, color = Color(0xFF9BA9BA), fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                Text("شناسه: ${user.id}", color = Color(0xFF718096), fontSize = 11.sp)
                Spacer(Modifier.height(8.dp))
                Text(if (user.role == "admin") "مدیر" else "عضو",
                    color = Color(0xFF67D5C2), fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(24.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("ارتباط مستقل", color = Color(0xFF9BA9BA), fontSize = 13.sp)
            Spacer(Modifier.weight(1f))
            Text("TGMX API", color = Color(0xFF67D5C2), fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(24.dp))
        Button(onClick = onSignOut, modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF273344),
                contentColor = Color.White)) { Text("خروج از حساب") }
    }
}
