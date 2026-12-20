package com.aaris.quran;

import android.content.res.AssetManager;
import com.aaris.quran.core.Ayah;

/** Both language tracks are installed with the app. Never substitute a word clip or a network source. */
final class RecitationAudio {
    static final String NAME = "Mishary Rashid Alafasy";
    static final String ATTRIBUTION = NAME + " · Islamic Network / AlQuran.cloud. Copyright remains with the reciter. "
            + "Free non-commercial educational use. https://alquran.cloud/terms-and-conditions";

    private final OfflineOpus arabic, urdu;

    RecitationAudio(AssetManager assets) {
        arabic = OfflineOpus.load(assets, "alafasy", 6236);
        urdu = OfflineOpus.load(assets, "urdu", 6236);
    }

    boolean includes(ListeningMode mode) {
        return (mode == ListeningMode.TRANSLATION || arabic != null)
                && (mode == ListeningMode.ARABIC || urdu != null);
    }

    OfflineOpus.Clip clip(Ayah record, boolean translation) {
        OfflineOpus pack = translation ? urdu : arabic;
        return pack == null ? null : pack.find(record.surah, record.number, 0);
    }
}
