package app.twinkmapper

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import app.twinkmapper.ui.RootScreen

class MainActivity : ComponentActivity() {
    private val connectivity by lazy { applicationContext.getSystemService(ConnectivityManager::class.java) }

    // Ленты всегда в локальной сети. Без привязки Android шлёт пакеты через мобильный интернет,
    // если в Wi-Fi нет интернета (точка самой ленты).
    private val wifiBinding = object : ConnectivityManager.NetworkCallback() {
        private var bound: Network? = null

        override fun onAvailable(network: Network) {
            bound = network
            connectivity.bindProcessToNetwork(network)
        }

        override fun onLost(network: Network) {
            if (network != bound) return
            bound = null
            connectivity.bindProcessToNetwork(null)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        connectivity.registerNetworkCallback(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
            wifiBinding,
        )
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    val vm: MainViewModel = viewModel()
                    RootScreen(vm)
                }
            }
        }
    }

    override fun onDestroy() {
        connectivity.unregisterNetworkCallback(wifiBinding)
        connectivity.bindProcessToNetwork(null)
        super.onDestroy()
    }
}
