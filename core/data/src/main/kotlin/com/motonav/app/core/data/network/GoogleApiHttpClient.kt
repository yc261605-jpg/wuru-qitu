package com.motonav.app.core.data.network

import okhttp3.OkHttpClient
import java.io.IOException

/** Dedicated transport for requests that carry a Google API key. */
object GoogleApiHttpClient {
    fun create(builder: OkHttpClient.Builder = OkHttpClient.Builder()): OkHttpClient =
        builder
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor { chain ->
                val url = chain.request().url
                if (!url.isHttps || url.port != 443 || url.host !in allowedHosts) {
                    throw IOException("Unexpected Google API destination")
                }
                chain.proceed(chain.request())
            }
            .build()

    private val allowedHosts = setOf("places.googleapis.com", "routes.googleapis.com")
}
