package com.Mirza.sentinelqr

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import coil.compose.AsyncImage
import com.Mirza.sentinelqr.ui.theme.SentinelQRTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

// --- LOCAL DATA STORAGE FOR HISTORY ---
data class ScanRecord(val data: String, val score: Int, val timestamp: Long)

fun saveScanToHistory(context: Context, data: String, score: Int) {
    val prefs = context.getSharedPreferences("SentinelHistory", Context.MODE_PRIVATE)
    val historySet = prefs.getStringSet("history", mutableSetOf())?.toMutableSet() ?: mutableSetOf()
    val timestamp = System.currentTimeMillis()
    historySet.add("$data|$score|$timestamp")
    prefs.edit().putStringSet("history", historySet).apply()
}

fun getScanHistory(context: Context): List<ScanRecord> {
    val prefs = context.getSharedPreferences("SentinelHistory", Context.MODE_PRIVATE)
    val historySet = prefs.getStringSet("history", emptySet()) ?: emptySet()

    return historySet.mapNotNull { recordString ->
        val parts = recordString.split("|")
        if (parts.size == 3) {
            try { ScanRecord(parts[0], parts[1].toInt(), parts[2].toLong()) } catch (e: Exception) { null }
        } else null
    }.sortedByDescending { it.timestamp }
}

// --- FINANCIAL FORENSICS ENGINE ---
data class PaymentInfo(
    val platform: String,
    val recipientId: String,
    val registeredName: String?,
    val amount: String?,
    val warnings: List<String>,
    val score: Int
)

fun analyzePaymentLink(data: String): PaymentInfo? {
    val lower = data.lowercase()
    val warnings = mutableListOf<String>()
    var score = 85 // Base score: Valid payment, requires human verification
    var platform = "Unknown Payment"
    var recipient = "Unknown"
    var name: String? = null
    var amount: String? = null

    // 1. Typosquatting & Phishing Check (Do this FIRST and exit if fake)
    val fakeDomains = listOf("paypa1", "peypal", "cash-app-", "venm0", "secure-upi")
    if (fakeDomains.any { lower.contains(it) }) {
        warnings.add("CRITICAL: Visual deception (typosquatting) detected! Do NOT pay.")
        return PaymentInfo("Suspected Phishing", recipient, name, amount, warnings, 15)
    }

    // 2. Normal Payment Parsing
    try {
        when {
            lower.startsWith("upi://") -> {
                platform = "UPI Transfer"
                val uri = Uri.parse(data)
                recipient = uri.getQueryParameter("pa") ?: "Hidden/Unknown"
                name = uri.getQueryParameter("pn")
                amount = uri.getQueryParameter("am")
                warnings.add("Always verify the Exact Registered Name with the merchant before sending funds.")
            }
            lower.contains("paypal.me") -> {
                platform = "PayPal"
                val parts = data.split("/")
                val meIndex = parts.indexOfFirst { it.lowercase().contains("paypal.me") }
                if (meIndex != -1 && parts.size > meIndex + 1) {
                    recipient = parts[meIndex + 1]
                    if (parts.size > meIndex + 2) amount = parts[meIndex + 2]
                }
            }
            lower.startsWith("bitcoin:") -> {
                platform = "Bitcoin Wallet"
                val cleanData = data.removePrefix("bitcoin:")
                val split = cleanData.split("?")
                recipient = split[0]
                if (split.size > 1) {
                    val uri = Uri.parse(data)
                    amount = uri.getQueryParameter("amount")
                }
                warnings.add("Crypto transactions are irreversible. Double-check the wallet address.")
                if (recipient.length !in 26..35 && !recipient.startsWith("bc1")) {
                    warnings.add("WARNING: Unusual Bitcoin address format.")
                    score = 40
                }
            }
            lower.contains("cash.app") -> {
                platform = "CashApp"
                val parts = data.split("/")
                recipient = parts.lastOrNull() ?: "Unknown"
            }
            else -> return null // Not a payment link, let the standard URL scanner handle it
        }
    } catch (e: Exception) {
        warnings.add("Malformed payment data. Proceed with extreme caution.")
        score = 30
    }

    return PaymentInfo(platform, recipient, name, amount, warnings, score)
}

class MainActivity : ComponentActivity() {

    private var hasCameraPermission by mutableStateOf(false)

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean -> hasCameraPermission = isGranted }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasCameraPermission = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (!hasCameraPermission) requestPermissionLauncher.launch(Manifest.permission.CAMERA)

        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        setContent {
            SentinelQRTheme {
                if (hasCameraPermission) SentinelAppNavigation()
                else Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("We need camera permission!", color = Color.White) }
            }
        }
    }
}

// --- APP ROUTER ---
@Composable
fun SentinelAppNavigation() {
    val navController = rememberNavController()

    NavHost(navController = navController, startDestination = "home") {
        composable("home") {
            HomeScreen(
                onNavigateToScanner = { navController.navigate("scanner") },
                onNavigateToHistory = { navController.navigate("history") }
            )
        }
        composable("scanner") {
            ScannerScreen(
                onCodeScanned = { rawData ->
                    val safeData = URLEncoder.encode(rawData, StandardCharsets.UTF_8.toString())
                    navController.navigate("result/$safeData") { popUpTo("scanner") { inclusive = true } }
                },
                onClose = { navController.popBackStack() }
            )
        }
        composable(
            route = "result/{scannedData}",
            arguments = listOf(navArgument("scannedData") { type = NavType.StringType })
        ) { backStackEntry ->
            val encodedData = backStackEntry.arguments?.getString("scannedData") ?: ""
            val decodedData = URLDecoder.decode(encodedData, StandardCharsets.UTF_8.toString())

            FullResultScreen(
                resultText = decodedData,
                onScanAnother = { navController.navigate("scanner") { popUpTo("result") { inclusive = true } } },
                onGoHome = { navController.navigate("home") { popUpTo(0) } }
            )
        }
        composable("history") { HistoryScreen(onBack = { navController.popBackStack() }) }
    }
}

// --- SCREEN 0: COMMAND CENTER DASHBOARD ---
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onNavigateToScanner: () -> Unit, onNavigateToHistory: () -> Unit) {
    val context = LocalContext.current
    var historyList by remember { mutableStateOf(emptyList<ScanRecord>()) }
    val dateFormatter = SimpleDateFormat("MMM dd, yyyy", Locale.getDefault())

    LaunchedEffect(Unit) { historyList = getScanHistory(context) }

    val totalScans = historyList.size
    val threatsBlocked = historyList.count { it.score < 40 }

    Scaffold(
        containerColor = Color(0xFF121212),
        topBar = {
            TopAppBar(
                title = { Text("Command Center", fontWeight = FontWeight.Bold, color = Color.White) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
                actions = { IconButton(onClick = onNavigateToHistory) { Icon(Icons.Filled.List, contentDescription = "History", tint = Color.White) } }
            )
        }
    ) { paddingValues ->
        Column(modifier = Modifier.fillMaxSize().padding(paddingValues).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Card(modifier = Modifier.weight(1f).height(100.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)), shape = RoundedCornerShape(16.dp)) {
                    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Total Scans", color = Color.Gray, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(totalScans.toString(), color = Color(0xFF4CAF50), fontSize = 32.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Card(modifier = Modifier.weight(1f).height(100.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF2C0B0B)), shape = RoundedCornerShape(16.dp)) {
                    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Threats Blocked", color = Color.Red, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(threatsBlocked.toString(), color = Color(0xFFFF5252), fontSize = 32.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Spacer(modifier = Modifier.height(48.dp))
            Box(
                modifier = Modifier.size(200.dp).clip(CircleShape).background(Color(0xFF00B0FF)).clickable { onNavigateToScanner() },
                contentAlignment = Alignment.Center
            ) {
                Box(modifier = Modifier.size(170.dp).clip(CircleShape).background(Color(0xFF121212)), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Filled.Search, contentDescription = "Scan", tint = Color(0xFF00B0FF), modifier = Modifier.size(64.dp))
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("SCAN NOW", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp, letterSpacing = 2.sp)
                    }
                }
            }
            Spacer(modifier = Modifier.height(48.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Recent Activity", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                TextButton(onClick = onNavigateToHistory) { Text("View All", color = Color(0xFF00B0FF)) }
            }
            Spacer(modifier = Modifier.height(8.dp))
            if (historyList.isEmpty()) Text("No scans yet. Secure your first link today.", color = Color.Gray, modifier = Modifier.padding(top = 16.dp))
            else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(historyList.take(3)) { record ->
                        val scoreColor = when { record.score >= 80 -> Color(0xFF4CAF50); record.score >= 40 -> Color(0xFFFFB74D); else -> Color(0xFFFF5252) }
                        Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E))) {
                            Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(modifier = Modifier.size(12.dp).clip(CircleShape).background(scoreColor))
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) { Text(record.data, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp) }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(dateFormatter.format(Date(record.timestamp)), color = Color.Gray, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

// --- SCREEN 1: PROFESSIONAL SCANNER ---
@Composable
fun ScannerScreen(onCodeScanned: (String) -> Unit, onClose: () -> Unit) {
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val context = LocalContext.current
    val cameraProviderFuture = remember { androidx.camera.lifecycle.ProcessCameraProvider.getInstance(context) }
    var hasNavigated by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<androidx.camera.core.Camera?>(null) }
    var isTorchOn by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { _ ->
                val previewView = androidx.camera.view.PreviewView(context)
                val executor = ContextCompat.getMainExecutor(context)
                cameraProviderFuture.addListener({
                    val cameraProvider = cameraProviderFuture.get()
                    val preview = androidx.camera.core.Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                    val imageAnalyzer = androidx.camera.core.ImageAnalysis.Builder().setBackpressureStrategy(androidx.camera.core.ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                        .also { it.setAnalyzer(executor, QrCodeAnalyzer { qrResult -> if (!hasNavigated) { hasNavigated = true; onCodeScanned(qrResult) } }) }
                    try { cameraProvider.unbindAll(); camera = cameraProvider.bindToLifecycle(lifecycleOwner, androidx.camera.core.CameraSelector.DEFAULT_BACK_CAMERA, preview, imageAnalyzer) } catch (_: Exception) { }
                }, executor)
                previewView
            }
        )

        ProfessionalScannerOverlay()

        IconButton(
            onClick = onClose,
            modifier = Modifier.align(Alignment.TopStart).padding(top = 48.dp, start = 16.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape)
        ) { Icon(Icons.Filled.Close, contentDescription = "Close Scanner", tint = Color.White) }

        FloatingActionButton(
            onClick = { isTorchOn = !isTorchOn; camera?.cameraControl?.enableTorch(isTorchOn) },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 60.dp),
            containerColor = if (isTorchOn) Color(0xFFFFB74D) else Color(0xFF1E1E1E)
        ) { CustomFlashlightIcon(isOn = isTorchOn) }
    }
}

@Composable
fun ProfessionalScannerOverlay() {
    val infiniteTransition = rememberInfiniteTransition(label = "laser_transition")
    val scanLinePosition by infiniteTransition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(animation = tween(2000, easing = LinearEasing), repeatMode = RepeatMode.Reverse), label = "laser_animation"
    )

    Canvas(modifier = Modifier.fillMaxSize()) {
        val canvasWidth = size.width; val canvasHeight = size.height; val squareSize = 250.dp.toPx()
        val left = (canvasWidth - squareSize) / 2; val top = (canvasHeight - squareSize) / 2
        val right = left + squareSize; val bottom = top + squareSize

        val backgroundPath = Path().apply { addRect(Rect(0f, 0f, canvasWidth, canvasHeight)); addRect(Rect(left, top, right, bottom)); fillType = PathFillType.EvenOdd }
        drawPath(backgroundPath, Color.Black.copy(alpha = 0.65f))

        val bracketLength = 40.dp.toPx(); val strokeWidth = 4.dp.toPx(); val bracketColor = Color(0xFF00B0FF)
        drawLine(bracketColor, Offset(left, top), Offset(left + bracketLength, top), strokeWidth); drawLine(bracketColor, Offset(left, top), Offset(left, top + bracketLength), strokeWidth)
        drawLine(bracketColor, Offset(right, top), Offset(right - bracketLength, top), strokeWidth); drawLine(bracketColor, Offset(right, top), Offset(right, top + bracketLength), strokeWidth)
        drawLine(bracketColor, Offset(left, bottom), Offset(left + bracketLength, bottom), strokeWidth); drawLine(bracketColor, Offset(left, bottom), Offset(left, bottom - bracketLength), strokeWidth)
        drawLine(bracketColor, Offset(right, bottom), Offset(right - bracketLength, bottom), strokeWidth); drawLine(bracketColor, Offset(right, bottom), Offset(right, bottom - bracketLength), strokeWidth)

        val laserY = top + (squareSize * scanLinePosition)
        drawLine(color = Color.Red, start = Offset(left, laserY), end = Offset(right, laserY), strokeWidth = 2.dp.toPx())
        drawLine(color = Color.Red.copy(alpha = 0.3f), start = Offset(left, laserY), end = Offset(right, laserY), strokeWidth = 12.dp.toPx())
    }
}

@Composable
fun CustomFlashlightIcon(isOn: Boolean) {
    val color = if (isOn) Color.Black else Color.White
    Canvas(modifier = Modifier.size(24.dp)) {
        val path = Path().apply { moveTo(6.dp.toPx(), 2.dp.toPx()); lineTo(18.dp.toPx(), 2.dp.toPx()); lineTo(18.dp.toPx(), 7.dp.toPx()); lineTo(14.dp.toPx(), 11.dp.toPx()); lineTo(14.dp.toPx(), 22.dp.toPx()); lineTo(10.dp.toPx(), 22.dp.toPx()); lineTo(10.dp.toPx(), 11.dp.toPx()); lineTo(6.dp.toPx(), 7.dp.toPx()); close() }
        drawPath(path, color)
        if (isOn) {
            drawLine(color, Offset(4.dp.toPx(), -2.dp.toPx()), Offset(0.dp.toPx(), -6.dp.toPx()), 2.dp.toPx())
            drawLine(color, Offset(12.dp.toPx(), -4.dp.toPx()), Offset(12.dp.toPx(), -10.dp.toPx()), 2.dp.toPx())
            drawLine(color, Offset(20.dp.toPx(), -2.dp.toPx()), Offset(24.dp.toPx(), -6.dp.toPx()), 2.dp.toPx())
        }
    }
}

// --- SCREEN 2: MULTI-LAYERED THREAT & PAYMENT DETECTION DASHBOARD ---
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullResultScreen(resultText: String, onScanAnother: () -> Unit, onGoHome: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current

    var liveScore by remember { mutableStateOf<Int?>(null) }
    var isCheckingNetwork by remember { mutableStateOf(false) }
    var threatDetails by remember { mutableStateOf<String?>(null) }

    // Financial state
    var paymentDetails by remember { mutableStateOf<PaymentInfo?>(null) }

    LaunchedEffect(resultText) {
        val parsedPayment = analyzePaymentLink(resultText)
        if (parsedPayment != null) {
            // It's a payment link! Use our new Forensics Engine
            paymentDetails = parsedPayment
            liveScore = parsedPayment.score
        } else if (android.util.Patterns.WEB_URL.matcher(resultText).matches()) {
            // Standard Web URL check
            isCheckingNetwork = true
            withContext(Dispatchers.IO) {
                try {
                    val okHttpClient = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
                    val safeUrl = if (!resultText.startsWith("http")) "https://$resultText" else resultText
                    var threatFound = false

                    try {
                        val urlhausFormBody = FormBody.Builder().add("url", safeUrl).build()
                        val urlhausRequest = Request.Builder().url("https://urlhaus-api.abuse.ch/v1/url/").post(urlhausFormBody).build()
                        val urlhausResponse = okHttpClient.newCall(urlhausRequest).execute()
                        val rawJsonString = urlhausResponse.body?.string() ?: ""
                        if (rawJsonString.isNotEmpty()) {
                            val jsonObject = JSONObject(rawJsonString)
                            if (jsonObject.optString("query_status") == "ok") {
                                threatFound = true
                                val threatName = jsonObject.optString("threat", "UNKNOWN_MALWARE").uppercase()
                                threatDetails = "SOURCE: URLhaus\nTYPE: $threatName"
                            }
                        }
                        urlhausResponse.close()
                    } catch (_: Exception) { }

                    if (!threatFound) {
                        try {
                            val apiKey = "AIzaSyAVh_wqIDe-W2s4DwnjmEEZ7EypwsvAci4"
                            val googleApiUrl = "https://safebrowsing.googleapis.com/v4/threatMatches:find?key=$apiKey"
                            val jsonBody = "{ \"client\": { \"clientId\": \"sentinelqr\", \"clientVersion\": \"1.0\" }, \"threatInfo\": { \"threatTypes\": [\"MALWARE\", \"SOCIAL_ENGINEERING\"], \"platformTypes\": [\"ANY_PLATFORM\"], \"threatEntryTypes\": [\"URL\"], \"threatEntries\": [{ \"url\": \"$safeUrl\" }] } }"
                            val requestBody = jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType())
                            val googleRequest = Request.Builder().url(googleApiUrl).post(requestBody).build()
                            val googleResponse = okHttpClient.newCall(googleRequest).execute()
                            val rawGoogleJson = googleResponse.body?.string() ?: ""
                            if (rawGoogleJson.contains("matches")) {
                                threatFound = true
                                val jsonObject = JSONObject(rawGoogleJson)
                                val matchesArray = jsonObject.optJSONArray("matches")
                                if (matchesArray != null && matchesArray.length() > 0) threatDetails = "SOURCE: Google Safe Browsing\nTYPE: ${matchesArray.getJSONObject(0).optString("threatType")}"
                            }
                            googleResponse.close()
                        } catch (_: Exception) { }
                    }
                    liveScore = if (threatFound) 15 else if (safeUrl.startsWith("https")) 95 else 50
                } catch (e: Exception) { liveScore = 10 }
            }
            isCheckingNetwork = false
        } else {
            // General text, Wifi, Contacts
            liveScore = 100
        }
    }

    LaunchedEffect(liveScore, isCheckingNetwork) {
        if (!isCheckingNetwork && liveScore != null) saveScanToHistory(context, resultText, liveScore!!)
    }

    val themeColor = when {
        liveScore == null || isCheckingNetwork -> Color.Gray
        liveScore!! >= 80 -> Color(0xFF4CAF50)
        liveScore!! >= 40 -> Color(0xFFFFB74D)
        else -> Color(0xFFFF5252)
    }

    Scaffold(
        containerColor = Color(0xFF121212),
        topBar = {
            TopAppBar(
                title = { Text("Security Scan Report", fontWeight = FontWeight.Bold, color = Color.White) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
                navigationIcon = { IconButton(onClick = onGoHome) { Icon(Icons.Filled.Home, contentDescription = "Home", tint = Color.White) } }
            )
        }
    ) { paddingValues ->
        Column(modifier = Modifier.fillMaxSize().padding(paddingValues).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {

            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(120.dp).padding(top = 16.dp)) {
                CircularProgressIndicator(
                    progress = { if (isCheckingNetwork || liveScore == null) 1f else liveScore!!.toFloat() / 100f },
                    modifier = Modifier.fillMaxSize(), color = if (isCheckingNetwork) Color.Cyan else themeColor, strokeWidth = 8.dp, trackColor = Color(0xFF333333)
                )
                Text(
                    text = if (isCheckingNetwork) "..." else liveScore?.toString() ?: "?",
                    color = if (isCheckingNetwork) Color.Cyan else themeColor, style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(24.dp))

            if (paymentDetails != null) {
                Card(modifier = Modifier.fillMaxWidth().border(1.dp, Color(0xFF00B0FF), RoundedCornerShape(12.dp)), colors = CardDefaults.cardColors(containerColor = Color(0xFF0A1929))) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Info, contentDescription = "Finance", tint = Color(0xFF00B0FF), modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("FINANCIAL FORENSICS", color = Color(0xFF00B0FF), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Text("Platform: ${paymentDetails!!.platform}", color = Color.White, fontWeight = FontWeight.SemiBold)
                        Text("Recipient ID: ${paymentDetails!!.recipientId}", color = Color.White)
                        if (paymentDetails!!.registeredName != null) Text("Registered Name: ${paymentDetails!!.registeredName}", color = Color(0xFFFFB74D), fontWeight = FontWeight.Bold)
                        if (paymentDetails!!.amount != null) Text("Amount Requested: ${paymentDetails!!.amount}", color = Color.White)

                        if (paymentDetails!!.warnings.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            paymentDetails!!.warnings.forEach { warning ->
                                Text(warning, color = if (liveScore!! < 40) Color.Red else Color(0xFFFFB74D), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E))) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("RAW SCANNED DATA", color = themeColor, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(text = resultText, color = Color.White, style = MaterialTheme.typography.bodyLarge)
                }
            }

            if (threatDetails != null && liveScore != null && liveScore!! < 40) {
                Spacer(modifier = Modifier.height(16.dp))
                Card(modifier = Modifier.fillMaxWidth().border(1.dp, Color.Red, RoundedCornerShape(12.dp)), colors = CardDefaults.cardColors(containerColor = Color(0xFF2C0B0B))) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Warning, contentDescription = "Warning", tint = Color.Red, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("THREAT FORENSICS DATA", color = Color.Red, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(text = threatDetails!!, color = Color(0xFFFFCDD2), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                    }
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            if ((android.util.Patterns.WEB_URL.matcher(resultText).matches() || paymentDetails != null) && !isCheckingNetwork && liveScore != null) {
                if (liveScore!! >= 40) {
                    Button(
                        onClick = { val safeUrl = if (!resultText.startsWith("http") && paymentDetails == null) "https://$resultText" else resultText; try { uriHandler.openUri(safeUrl) } catch (_: Exception) { } },
                        modifier = Modifier.fillMaxWidth().height(56.dp), colors = ButtonDefaults.buttonColors(containerColor = themeColor), shape = RoundedCornerShape(12.dp)
                    ) { Text(if (paymentDetails != null) "PROCEED TO PAYMENT" else "PROCEED TO WEBSITE", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium) }
                    Spacer(modifier = Modifier.height(12.dp))
                } else {
                    Text("CONNECTION BLOCKED FOR YOUR SAFETY", color = Color(0xFFFF5252), fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 12.dp))
                }
            }

            Button(
                onClick = onScanAnother, modifier = Modifier.fillMaxWidth().height(50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray), shape = RoundedCornerShape(12.dp)
            ) { Text("Scan Another Code", color = Color.White, fontWeight = FontWeight.Bold) }
        }
    }
}

// --- SCREEN 3: SCAN HISTORY LOG ---
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var historyList by remember { mutableStateOf(getScanHistory(context)) }
    val dateFormatter = SimpleDateFormat("MMM dd, yyyy - hh:mm a", Locale.getDefault())

    Scaffold(
        containerColor = Color(0xFF121212),
        topBar = {
            TopAppBar(
                title = { Text("Scan History", fontWeight = FontWeight.Bold, color = Color.White) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Filled.ArrowBack, contentDescription = "Back", tint = Color.White) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
                actions = {
                    IconButton(onClick = { context.getSharedPreferences("SentinelHistory", Context.MODE_PRIVATE).edit().clear().apply(); historyList = emptyList() }) {
                        Icon(Icons.Filled.Delete, contentDescription = "Clear History", tint = Color.Red)
                    }
                }
            )
        }
    ) { paddingValues ->
        if (historyList.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(paddingValues), contentAlignment = Alignment.Center) {
                Text("No scans yet. Go catch some malware!", color = Color.Gray, fontSize = 16.sp)
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize().padding(paddingValues).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(historyList) { record ->
                    val color = when { record.score >= 80 -> Color(0xFF4CAF50); record.score >= 40 -> Color(0xFFFFB74D); else -> Color(0xFFFF5252) }
                    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)), shape = RoundedCornerShape(12.dp)) {
                        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(color), contentAlignment = Alignment.Center) {
                                Text(record.score.toString(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            }
                            Spacer(modifier = Modifier.width(16.dp))
                            Column {
                                Text(record.data, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(dateFormatter.format(Date(record.timestamp)), color = Color.Gray, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}git status