package com.omestrem.livetv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Caseta de cautare pentru televizor.
 *
 * Trei capcane stiute din Samus, toate ocolite aici:
 *
 *  1. **Tastatura nu se inchidea.** Tasta de accept isi schimba eticheta dupa
 *     limba (Search / Next / „Weiter"), deci se trateaza TOATE actiunile, nu
 *     doar `onSearch`.
 *  2. **Campul inghitea D-pad-ul.** Un TextField consuma sagetile pentru
 *     cursorul lui, deci focusul nu mai putea iesi. Cat timp NU scriem, toate
 *     cele patru directii se trimit mai departe la `focusManager`.
 *  3. **`clearFocus()` la accept lasa ecranul mort.** Dupa inchiderea
 *     tastaturii nu mai era niciun nod focusat si telecomanda nu mai facea
 *     nimic. Corect: doar oprim scrisul si ascundem tastatura, focusul ramane.
 *
 * Tiparul e „tastatura numai la OK": campul e `readOnly` pana apesi OK pe el.
 */
@Composable
fun CasetaCautare(
    text: String,
    peText: (String) -> Unit,
    modifier: Modifier = Modifier,
    sugestie: String = "Caută un canal…",
    /**
     * Cere focusul la aparitie. Cand sunt mai multe casete pe ecran trebuie
     * `true` doar la PRIMA: altfel fiecare si-l cere si castiga ultima, deci
     * focusul sare pe ultimul camp (vazut pe Cube, la ecranul de liste).
     */
    focusAutomat: Boolean = true,
) {
    // Pe ATINGERE campul e dintotdeauna editabil: tiparul „readOnly pana la
    // OK" exista doar ca sagetile telecomenzii sa nu mute cursorul. Pe telefon
    // il facea nefolosibil — `.clickable` de pe cutie nu se chema niciodata,
    // fiindca `BasicTextField` inghite atingerea, deci tastatura nu aparea
    // (semnalat de user, probat pe telefonul lui).
    val ctxCaseta = androidx.compose.ui.platform.LocalContext.current
    val atingere = remember { eAtingere(ctxCaseta) }
    var scriem by remember { mutableStateOf(atingere) }
    var focus by remember { mutableStateOf(false) }
    val tastatura = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val cerere = remember { FocusRequester() }

    // Focusul si tastatura se cer DUPA ce campul a devenit editabil. Cerute
    // in acelasi cadru cu `scriem = true`, ajung pe un camp inca `readOnly`
    // si se pierd — de aceea pe telefon atingerea nu deschidea tastatura,
    // desi codul o chema (semnalat de user). A sasea capcana de acelasi fel
    // din proiect: in Compose conteaza CAND ceri, nu doar ca ceri.
    // Doar pe telecomanda: acolo scrierea porneste la OK, iar focusul si
    // tastatura trebuie cerute DUPA ce campul a devenit editabil. Pe atingere
    // le face sistemul singur, cand utilizatorul atinge campul.
    LaunchedEffect(scriem) {
        if (scriem && !atingere) {
            runCatching { cerere.requestFocus() }
            tastatura?.show()
        }
    }

    fun incheie() {
        scriem = false
        tastatura?.hide()
        // NU `clearFocus()`: campul redevine readOnly si PASTREAZA focusul.
    }

    Box(
        modifier
            .height(52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (focus) Culori.PanouFocus else Culori.Panou)
            .border(2.dp, if (focus) Culori.PanouFocus else Culori.Accent,
                RoundedCornerShape(12.dp))
            // Pe telefon campul ramanea readOnly la nesfarsit: scrierea
            // pornea DOAR la OK, deci atingerea nu facea nimic si tastatura
            // nu aparea niciodata.
,
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicTextField(
            value = text,
            onValueChange = peText,
            readOnly = !scriem && !atingere,
            singleLine = true,
            textStyle = TextStyle(
                color = if (focus) Culori.Fundal else Culori.Text,
                fontSize = 17.sp, fontWeight = FontWeight.Bold,
            ),
            cursorBrush = SolidColor(if (focus) Culori.Fundal else Culori.Text),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = { incheie() }, onDone = { incheie() },
                onGo = { incheie() }, onNext = { incheie() }, onSend = { incheie() },
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .focusRequester(cerere)
                .onFocusChanged { focus = it.isFocused }
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when {
                        // OK pe camp = incepem sa scriem (tastatura apare singura).
                        !scriem && (ev.key == Key.Enter || ev.key == Key.DirectionCenter) -> {
                            scriem = true; true
                        }
                        // Inapoi NU se consuma aici. Tastatura sistemului inghite
                        // oricum primul Inapoi ca sa se ascunda; daca il mancam
                        // si noi pe al doilea, ecranul ramanea in cautare si
                        // Inapoi parea ca nu face nimic. Oprim doar scrisul si
                        // lasam evenimentul mai departe, la BackHandler-ul care
                        // inchide cautarea.
                        scriem && ev.key == Key.Back -> { incheie(); false }
                        // Cat timp nu scriem, sagetile sunt ale navigarii, nu ale cursorului.
                        !scriem -> when (ev.key) {
                            Key.DirectionUp -> { focusManager.moveFocus(FocusDirection.Up); true }
                            Key.DirectionDown -> { focusManager.moveFocus(FocusDirection.Down); true }
                            Key.DirectionLeft -> { focusManager.moveFocus(FocusDirection.Left); true }
                            Key.DirectionRight -> { focusManager.moveFocus(FocusDirection.Right); true }
                            else -> false
                        }
                        else -> false
                    }
                },
        )
        if (text.isEmpty()) {
            Text(sugestie,
                color = if (focus) Culori.Fundal.copy(alpha = 0.6f) else Culori.TextSters,
                fontSize = 17.sp, modifier = Modifier.padding(horizontal = 18.dp))
        }
    }

    LaunchedEffect(Unit) { if (focusAutomat) runCatching { cerere.requestFocus() } }
}
