package com.motonav.app.core.data.speedcam

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 離線假 HTTP 伺服器（OkHttp 應用層 Interceptor）：依完整網址回應預錄內容，並記錄每一次請求。
 * 專案以 OkHttp 5 為主，離線快取只有 OkHttp 4 版 MockWebServer（版本不相容），因此以此代替。
 * [Route.redirectTo] 可模擬「最終網址」被導向到另一台主機（response.request.url 會是導向後的網址）。
 */
class FakeHttp {
    data class Route(
        val code: Int = 200,
        val body: ByteArray = ByteArray(0),
        val contentType: String = "application/octet-stream",
        val redirectTo: String? = null,
        val failWith: IOException? = null,
    )

    private val routes = HashMap<String, Route>()
    val requests: MutableList<String> = CopyOnWriteArrayList()

    fun on(url: String, route: Route): FakeHttp = apply { routes[normalize(url)] = route }

    fun onJson(url: String, json: String): FakeHttp =
        on(url, Route(body = json.toByteArray(Charsets.UTF_8), contentType = "application/json"))

    fun onBytes(url: String, bytes: ByteArray): FakeHttp = on(url, Route(body = bytes))

    fun onFail(url: String, message: String = "模擬連線失敗"): FakeHttp =
        on(url, Route(failWith = IOException(message)))

    fun countRequests(predicate: (String) -> Boolean): Int = requests.count(predicate)

    val client: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(
            Interceptor { chain ->
                val req = chain.request()
                val key = normalize(req.url.toString())
                requests.add(key)
                val route = routes[key] ?: Route(code = 404, body = "not found".toByteArray())
                route.failWith?.let { throw it }
                val finalRequest = route.redirectTo?.let { Request.Builder().url(it).build() } ?: req
                Response.Builder()
                    .request(finalRequest)
                    .protocol(Protocol.HTTP_1_1)
                    .code(route.code)
                    .message(if (route.code == 200) "OK" else "ERR")
                    .body(route.body.toResponseBody(route.contentType.toMediaType()))
                    .build()
            },
        )
        .build()

    private fun normalize(url: String): String = url.toHttpUrlOrNull()?.toString() ?: url
}
