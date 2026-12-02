package com.omestrem.livetv.providers;

import org.json.JSONObject;

/**
 * Raspunsul unui catalog de furnizor: fie JSON-ul, fie eroarea.
 *
 * Inlocuieste `LiveTvClient.Callback` din OmeStream. Clasa aceea era un client
 * pentru un backend extern configurat la build (`LIVE_TV_BASE_URL`,
 * `LIVE_TV_API_KEY`), iar cataloagele o foloseau doar pentru tipul asta.
 * Aplicatia nu are server propriu, deci a ramas numai interfata.
 */
public interface Callback {
    void done(JSONObject json, Exception error);
}
