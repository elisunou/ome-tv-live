package com.omestrem.livetv.ui

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.content.pm.PackageManager

/**
 * Ce fel de aparat ne foloseste.
 *
 * Aplicatia e scrisa pentru telecomanda, dar se instaleaza si pe telefon
 * (manifestul nu cere leanback). Fara distinctia asta, pe telefon jumatate
 * din lucruri nu se pot face deloc: cautarea intra in scriere doar la OK,
 * favoritele cer apasare lunga PE TASTA, iar in redare nimic nu raspunde la
 * deget.
 *
 * NU ne luam dupa ecranul tactil singur: multe boxuri Android raporteaza
 * `FEATURE_TOUCHSCREEN` desi se folosesc cu telecomanda. Televizorul se
 * recunoaste dupa modul de interfata, care e sigur.
 */
fun eAtingere(c: Context): Boolean {
    val tv = (c.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)
        ?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
    if (tv) return false
    if (c.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return false
    return c.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
}
