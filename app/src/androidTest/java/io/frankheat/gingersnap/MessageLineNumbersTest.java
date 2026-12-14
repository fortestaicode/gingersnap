package io.frankheat.gingersnap;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.view.View;
import android.view.Gravity;
import android.text.InputType;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.ArrayList;
import static org.junit.Assert.*;

/** Native Android layout checks: wrapped visual rows must never receive another logical line number. */
@RunWith(AndroidJUnit4.class)
public class MessageLineNumbersTest {
    @Test
    public void nativeEditorWrapsWithoutRenumberingAndTracksNewlineEdits() {
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(
                        () -> {
                            var context =
                                    new androidx.appcompat.view.ContextThemeWrapper(
                                            InstrumentationRegistry.getInstrumentation()
                                                    .getTargetContext(),
                                            R.style.Theme_Gingersnap);
                            var view = new NumberedMessageEditText(context);
                            view.setTypeface(Typeface.MONOSPACE);
                            view.setTextSize(13);
                            view.setGravity(Gravity.TOP | Gravity.LEFT);
                            view.setInputType(
                                    InputType.TYPE_CLASS_TEXT
                                            | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
                            view.setHorizontallyScrolling(false);
                            view.setPadding(12, 12, 12, 12);
                            String text =
                                    "GET / HTTP/1.1\nX-Long: "
                                            + "header-value ".repeat(45)
                                            + "\n\n{\n  \"description\": \""
                                            + "wrapped JSON string ".repeat(30)
                                            + "\"\n}";
                            view.setText(text);
                            layout(view, 260, 400);
                            assertTrue(view.getLayout().getLineCount() > 10);
                            var numbers = new ArrayList<Integer>();
                            for (int row = 0; row < view.getLineCount(); row++) {
                                int n = view.numberForVisualLine(row);
                                if (n > 0) numbers.add(n);
                            }
                            assertEquals(java.util.List.of(1, 2, 3, 4, 5, 6), numbers);
                            assertEquals(text, view.getText().toString());
                            view.getText().insert(text.indexOf("X-Long:"), "Extra: value\n");
                            layout(view, 260, 400);
                            numbers.clear();
                            for (int row = 0; row < view.getLineCount(); row++) {
                                int n = view.numberForVisualLine(row);
                                if (n > 0) numbers.add(n);
                            }
                            assertEquals(java.util.List.of(1, 2, 3, 4, 5, 6, 7), numbers);
                            view.scrollTo(0, view.getLayout().getLineTop(5));
                            Bitmap image = Bitmap.createBitmap(260, 400, Bitmap.Config.ARGB_8888);
                            try {
                                view.draw(new Canvas(image));
                            } finally {
                                image.recycle();
                            }
                        });
    }

    @Test
    public void virtualizedContinuationOmitsItsFirstNumberAndHexReservesNoGutter() {
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(
                        () -> {
                            var context =
                                    new androidx.appcompat.view.ContextThemeWrapper(
                                            InstrumentationRegistry.getInstrumentation()
                                                    .getTargetContext(),
                                            R.style.Theme_Gingersnap);
                            var view = new NumberedMessageTextView(context);
                            view.setTypeface(Typeface.MONOSPACE);
                            view.setTextSize(13);
                            view.setPadding(12, 0, 12, 0);
                            String text =
                                    "continued header value ".repeat(15)
                                            + "\n\n{\n  \"key\": \"value\"\n}";
                            view.setText(text);
                            view.numbering(true, 12, false, 16, false);
                            layout(view, 260, 600);
                            var numbers = new ArrayList<Integer>();
                            for (int row = 0; row < view.getLineCount(); row++) {
                                int n = view.numberForVisualLine(row);
                                if (n > 0) numbers.add(n);
                            }
                            assertEquals(java.util.List.of(13, 14, 15, 16), numbers);
                            assertTrue(view.getPaddingLeft() > 12);
                            view.numbering(false, 0, true, 0, false);
                            layout(view, 260, 600);
                            assertEquals(12, view.getPaddingLeft());
                            assertEquals(0, view.numberForVisualLine(0));
                            assertEquals(text, view.getText().toString());
                        });
    }

    private void layout(View view, int width, int height) {
        if (view.getLayoutParams() == null)
            view.setLayoutParams(new android.view.ViewGroup.LayoutParams(width, height));
        view.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, width, height);
    }
}
