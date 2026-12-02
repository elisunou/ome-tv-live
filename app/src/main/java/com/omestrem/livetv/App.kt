package com.omestrem.livetv

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.omestrem.livetv.net.Http
import okhttp3.OkHttpClient

/**
 * Aplicatia. Pe langa initializarea retelei, configureaza si incarcatorul de
 * imagini.
 *
 * De ce un User-Agent propriu pentru sigle: Coil cere imaginile cu
 * `okhttp/4.12.0`, iar Wikimedia raspunde 403 la el (verificat: 403 cu
 * `okhttp/4.12.0`, 200 cu unul de browser). Multe sigle de canal sunt gazduite
 * acolo — Rai 1, Rai 3, CNN International, DW, Food Network — si apareau ca
 * dreptunghiuri goale desi URL-ul era bun. Nu e o limitare a lor: Wikimedia
 * cere doar un User-Agent descriptiv.
 */
class App : Application(), ImageLoaderFactory {

    override fun onCreate() {
        super.onCreate()
        dosarCache = cacheDir
        Http.init(this)
    }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .okHttpClient {
                OkHttpClient.Builder()
                    .addInterceptor { lant ->
                        lant.proceed(
                            lant.request().newBuilder()
                                .header("User-Agent", UA_IMAGINI)
                                .build()
                        )
                    }
                    .build()
            }
            .crossfade(true)
            .build()

    companion object {
        /**
         * Dosarul de cache al aplicatiei, pentru lucruri care trebuie sa
         * supravietuiasca repornirii — vezi [com.omestrem.livetv.data.XmltvEpg].
         */
        @Volatile var dosarCache: java.io.File? = null

        const val UA_IMAGINI =
            "Mozilla/5.0 (Linux; Android 9; AFTGAZL) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/138.0.0.0 Safari/537.36 OmeTvLive/0.1"
    }
}
