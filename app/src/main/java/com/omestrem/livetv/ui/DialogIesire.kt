package com.omestrem.livetv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Garda la iesirea din aplicatie.
 *
 * Pe telecomanda, Inapoi se apasa des din reflex, iar o aplicatie care se
 * inchide din prima apasare e suparatoare. Focusul porneste pe **NU**, ca o
 * apasare din greseala pe OK sa nu inchida nimic.
 */
@Composable
fun DialogIesire(peDa: () -> Unit, peNu: () -> Unit) {
    val nu = remember { FocusRequester() }

    Box(
        Modifier.fillMaxSize().background(Color(0xCC000000)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.width(300.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Culori.Panou)
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Ieși din aplicație?", color = Culori.Text,
                fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ButonDialog("DA", Modifier.weight(1f), peClic = peDa)
                ButonDialog("NU", Modifier.weight(1f).focusRequester(nu), peClic = peNu)
            }
        }
    }

    // Focusul porneste pe NU, nu pe DA.
    LaunchedEffect(Unit) { runCatching { nu.requestFocus() } }
}

@Composable
private fun ButonDialog(
    eticheta: String,
    modifier: Modifier = Modifier,
    peClic: () -> Unit,
) {
    var focus by remember { mutableStateOf(false) }
    Box(
        // Fara chenar: fundalul plin al focusului e de ajuns, iar un chenar pe
        // butonul nefocusat slabeste semnalul — aceeasi regula ca in panoul
        // lateral si in bara de categorii.
        modifier.height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (focus) Culori.PanouFocus else Culori.Card)
            .onFocusChanged { focus = it.isFocused }
            .focusable()
            .clickable(onClick = peClic),
        contentAlignment = Alignment.Center,
    ) {
        Text(eticheta, color = if (focus) Culori.Fundal else Culori.Text,
            fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}
