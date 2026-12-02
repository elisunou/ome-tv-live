package com.omestrem.livetv.data

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Raportul pe care un tester ni-l trimite cand ceva nu merge.
 *
 * Aduna ce lipseste de obicei dintr-un „la mine nu merge": aparatul, setarile,
 * ultima eroare de redare si jurnalul aplicatiei.
 */
object Jurnal {

    /** Ultima incercare de redare esuata, pastrata si dupa iesirea din player. */
    @Volatile private var ultimaEroare: String = ""

    fun eroare(canal: String, furnizor: String, mesaj: String) {
        ultimaEroare = "${ceas()} · $canal · $furnizor · $mesaj"
    }

    private fun ceas(): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

    /** Numele fisierului: cu data si ora, ca sa nu se suprascrie intre ele. */
    private fun numeFisier(): String =
        "ome-livetv-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"

    /**
     * WebView-ul aparatului.
     *
     * Conteaza: rezerva de asociere rdslive (Turnstile) ruleaza INTR-UN
     * WebView, iar cutiile Android TV il au des vechi sau deloc. Fara linia
     * asta nu putem deosebi „asocierea a esuat" de „aparatul n-are cu ce".
     */
    private fun webview(c: Context): String = runCatching {
        val p = android.webkit.WebView.getCurrentWebViewPackage()
            ?: return "LIPSEȘTE (fără WebView, asocierea prin Turnstile nu poate rula)"
        "${p.packageName} ${p.versionName}"
    }.getOrElse { "necunoscut (${it.javaClass.simpleName})" }

    // ---- ce scrie inauntru ----

    fun compune(c: Context): String {
        val sb = StringBuilder()
        val versiune = runCatching {
            c.packageManager.getPackageInfo(c.packageName, 0).versionName
        }.getOrNull().orEmpty()

        sb.appendLine("=== OME TV Live — raport ===")
        sb.appendLine("cand      : ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
        sb.appendLine("aplicatia : $versiune")
        sb.appendLine("aparatul  : ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        sb.appendLine("Android   : ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine("WebView   : " + webview(c))
        sb.appendLine()

        sb.appendLine("--- setari ---")
        sb.appendLine("decodare  : ${if (Setari.decodareSoftware(c)) "software" else "hardware"}")
        sb.appendLine("imagine   : ${Setari.imagine(c).eticheta}")
        sb.appendLine("buffer    : ${Setari.buffer(c)} s")
        val oprite = Setari.oprite(c)
        sb.appendLine("furnizori : " + Setari.ordine(c).joinToString(", ") {
            Setari.numeFurnizor(it) + if (it in oprite) " (OPRIT)" else ""
        })
        val liste = ListeM3u.toate(c)
        sb.appendLine("liste     : ${liste.size}" + if (liste.isEmpty()) "" else
            " · " + liste.joinToString(", ") { it.nume })
        sb.appendLine("canale    : ${runCatching { Catalog.incarca(c).size }.getOrDefault(-1)}")
        sb.appendLine()

        sb.appendLine("--- ultima eroare de redare ---")
        sb.appendLine(ultimaEroare.ifEmpty { "(niciuna)" })
        sb.appendLine()

        sb.appendLine("--- jurnalul aplicatiei ---")
        sb.appendLine(logcat())
        return curata(sb.toString())
    }

    /**
     * Etichetele sub care scrie aplicatia. Cand adaugi una noua in cod,
     * adaug-o si aici, altfel liniile ei nu ajung in raport.
     */
    private val ETICHETE = listOf(
        "RDSVID", "RDSPAIR", "ExoLiveTvPlayer", "XmltvEpg", "Catalog",
        "Rezolvator", "M3uParser", "TvZone", "AntenaLive", "ListeM3u",
        "BackendRds", "IptvOrg", "Jurnal", "omestrem",
    )

    /**
     * Jurnalul propriului proces. O aplicatie isi poate citi propriile linii
     * fara nicio permisiune; daca aparatul refuza, spunem asta in clar in loc
     * sa trimitem un raport care pare gol fara motiv.
     *
     * Se intorc DOUA parti, si asta conteaza mai mult decat pare: pe un
     * telefon Samsung, din ultimele 600 de linii ale procesului nostru doar
     * DOUA erau ale aplicatiei — restul, zgomot de sistem scris sub acelasi
     * pid. Raportul unui tester devenea inutil tocmai pe aparatul pe care
     * aveam nevoie de el. Deci intai liniile NOASTRE, apoi putin context.
     */
    private fun logcat(): String = runCatching {
        val p = Runtime.getRuntime().exec(
            arrayOf("logcat", "-d", "-v", "time", "--pid=" + android.os.Process.myPid())
        )
        val text = p.inputStream.bufferedReader().use { it.readText() }
        p.destroy()
        val linii = text.trim().lines()
        val aleNoastre = linii.filter { l -> ETICHETE.any { l.contains(it) } }
        buildString {
            appendLine("· liniile aplicației (${aleNoastre.size}):")
            appendLine(aleNoastre.takeLast(400).joinToString("\n").ifBlank { "(niciuna)" })
            appendLine()
            appendLine("· context, ultimele linii ale procesului:")
            appendLine(linii.takeLast(150).joinToString("\n"))
        }
    }.getOrElse { "(nu am putut citi jurnalul: ${it.message})" }
        .ifBlank { "(gol)" }

    /**
     * Scoate DOAR credentialele din listele private ale utilizatorului.
     *
     * Jetoanele furnizorilor publici (`stream-token`, `vid`, `t_<timp>-...`)
     * se pastreaza dinadins: sunt chiar ce ajuta la diagnosticare, nu secrete
     * ale testerului. Ce nu trebuie sa plece sunt datele lui de abonament —
     * `user:parola` in adresa listei si perechea username/password a liniilor
     * Xtream, care dau acces la un cont platit.
     */
    fun curata(text: String): String = text
        .replace(Regex("//[^/@\\s]+:[^/@\\s]+@"), "//***:***@")
        .replace(
            Regex("(?i)\\b(username|password|user|pass)=[^&\\s\"']+"),
            "$1=***",
        )

    // ---- unde ajunge ----

    /** Scrie raportul in dosarul aplicatiei si intoarce fisierul. */
    fun scrie(c: Context): File {
        val dosar = File(c.cacheDir, "jurnale").apply { mkdirs() }
        // Pastram doar ultimele cateva, sa nu se adune la nesfarsit.
        dosar.listFiles()?.sortedBy { it.lastModified() }?.dropLast(4)?.forEach { it.delete() }
        return File(dosar, numeFisier()).apply { writeText(compune(c)) }
    }

    /**
     * O copie in Descarcari, ca sa existe si cand foaia de partajare lipseste
     * — pe boxurile ieftine si pe unele televizoare chiar lipseste.
     *
     * Intoarce calea aratata utilizatorului, sau null daca n-a mers.
     */
    fun inDescarcari(c: Context, f: File): String? = runCatching {
        if (Build.VERSION.SDK_INT >= 29) {
            val valori = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, f.name)
                put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/plain")
            }
            val uri = c.contentResolver.insert(
                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, valori
            ) ?: return null
            c.contentResolver.openOutputStream(uri)?.use { it.write(f.readBytes()) }
            "Descărcări/${f.name}"
        } else {
            // Sub API 29, Descarcarile publice cer permisiune de stocare —
            // probat pe Fire OS (API 28): fara ea scrierea esueaza tacut si
            // raportul parea pierdut. Scriem in dosarul aplicatiei de pe
            // cardul extern, care nu cere nimic si pe care gestionarele de
            // fisiere de pe aparatele vechi il deschid.
            val dir = File(
                c.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)
                    ?: return null,
                ""
            ).apply { mkdirs() }
            val tinta = File(dir, f.name)
            tinta.writeBytes(f.readBytes())
            tinta.absolutePath.removePrefix("/storage/emulated/0/")
        }
    }.getOrNull()

    /** Deschide foaia de partajare. `false` daca aparatul n-are ce deschide. */
    fun partajeaza(c: Context, f: File): Boolean = runCatching {
        val uri = androidx.core.content.FileProvider.getUriForFile(
            c, c.packageName + ".jurnale", f
        )
        val i = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            putExtra(android.content.Intent.EXTRA_SUBJECT, "OME TV Live — raport")
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val alegere = android.content.Intent.createChooser(i, "Trimite raportul")
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        c.startActivity(alegere)
        true
    }.getOrDefault(false)
}
