package com.reikuro.kino.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.reikuro.kino.data.KinoSettings
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
object DataSourceFactoryProvider {

    fun buildOkHttp(
        useTor: Boolean,
        torHost: String,
        torPort: Int,
    ): OkHttpClient {
        val dispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 32
            maxRequestsPerHost = 16
        }
        val builder = OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(okhttp3.ConnectionPool(16, 5, TimeUnit.MINUTES))
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)

        if (useTor) {
            val proxy = Proxy(
                Proxy.Type.SOCKS,
                InetSocketAddress.createUnresolved(torHost.ifBlank { "127.0.0.1" }, torPort.coerceIn(1, 65535))
            )
            builder.proxy(proxy)
            // Prevent local DNS leaks for .onion hosts by returning an unresolved placeholder; SOCKS5 resolves remotely
            builder.dns(object : okhttp3.Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    return if (hostname.endsWith(".onion", ignoreCase = true)) {
                        listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
                    } else {
                        okhttp3.Dns.SYSTEM.lookup(hostname)
                    }
                }
            })
        }
        return builder.build()
    }

    fun create(
        context: Context,
        settings: KinoSettings,
        uri: Uri? = null,
        headers: Map<String, String> = emptyMap(),
    ): DataSource.Factory {
        val isOnion = uri?.host?.endsWith(".onion", ignoreCase = true) == true
        val useTor = settings.torEnabled || (settings.torAutoOnion && isOnion)
        val client = buildOkHttp(useTor, settings.torHost, settings.torPort)
        val httpFactory = OkHttpDataSource.Factory(client).apply {
            setUserAgent(headers["User-Agent"] ?: "Kino/1.0 (Android; Media3)")
            if (headers.isNotEmpty()) {
                setDefaultRequestProperties(headers)
            }
        }
        return DefaultDataSource.Factory(context, httpFactory)
    }
}
