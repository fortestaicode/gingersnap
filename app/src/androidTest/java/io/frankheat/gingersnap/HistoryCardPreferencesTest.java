package io.frankheat.gingersnap;

import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HistoryCardLayout.*;

public class HistoryCardPreferencesTest {
    @Test
    public void fieldsPersistRejectEmptySelectionAndResetOnlyLayout() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String name = "layout-test-" + UUID.randomUUID();
        try {
            AppSettings prefs = new AppSettings(context, name);
            assertEquals(defaults(), prefs.historyFields());
            prefs.setMessageTheme(AppSettings.MessageTheme.PLAIN);
            var selected = EnumSet.of(Field.ID, Field.HOST, Field.EXTENSION);
            prefs.setHistoryFields(selected);
            assertEquals(selected, new AppSettings(context, name).historyFields());
            assertThrows(
                    IllegalArgumentException.class,
                    () -> prefs.setHistoryFields(EnumSet.noneOf(Field.class)));
            assertEquals(selected, new AppSettings(context, name).historyFields());
            prefs.setHistoryFields(EnumSet.of(Field.DATE));
            assertEquals(EnumSet.of(Field.DATE), new AppSettings(context, name).historyFields());
            prefs.setHistoryFields(EnumSet.of(Field.HOST));
            assertFalse(new AppSettings(context, name).historyFields().contains(Field.DATE));
            prefs.resetHistoryFields();
            assertEquals(defaults(), new AppSettings(context, name).historyFields());
            assertEquals(AppSettings.MessageTheme.PLAIN, prefs.messageTheme());
        } finally {
            context.getSharedPreferences(name, 0).edit().clear().commit();
            context.deleteSharedPreferences(name);
        }
    }

    @Test
    public void legacySelectionsKeepThePreviouslyVisibleDateAndInvalidSelectionsRecover() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String name = "layout-legacy-" + UUID.randomUUID();
        try {
            var raw = context.getSharedPreferences(name, 0);
            raw.edit().putStringSet("history_card_fields", Set.of("ID", "HOST")).commit();
            var prefs = new AppSettings(context, name);
            assertEquals(EnumSet.of(Field.ID, Field.DATE, Field.HOST), prefs.historyFields());
            raw.edit().putStringSet("history_card_fields", Set.of()).commit();
            assertEquals(EnumSet.of(Field.DATE), prefs.historyFields());
            raw.edit()
                    .putStringSet("history_card_fields", Set.of("REMOVED_FIELD"))
                    .putBoolean("history_card_date_configured", true)
                    .commit();
            assertEquals(EnumSet.of(Field.DATE), prefs.historyFields());
        } finally {
            context.deleteSharedPreferences(name);
        }
    }
}
