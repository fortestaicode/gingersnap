package io.frankheat.gingersnap;

/** Native color mapping of highlight.js 11.11.1 GitHub/GitHub Dark scopes.
 * See docs/third-party.md#syntax-colors for the original styles and license.
 * HTTP header values and punctuation deliberately inherit the base foreground.
 */
public final class HttpTheme {
    public final int foreground, background;
    private final boolean dark;

    public HttpTheme(boolean dark) {
        this.dark = dark;
        foreground = dark ? 0xffc9d1d9 : 0xff24292e;
        background = dark ? 0xff0d1117 : 0xffffffff;
    }

    public int color(HttpSyntax.Kind kind) {
        return switch (kind) {
            // HTTP grammar: method=keyword, target=string, version=meta,
            // status=number, header name=attribute. Values have no sub-scopes.
            case METHOD, KEYWORD -> dark ? 0xffff7b72 : 0xffd73a49;
            case TARGET, STRING -> dark ? 0xffa5d6ff : 0xff032f62;
            case HEADER,
                    KEY,
                    ATTRIBUTE,
                    VERSION,
                    NUMBER,
                    LITERAL,
                    INFORMATIONAL,
                    SUCCESS,
                    REDIRECT,
                    CLIENT_ERROR,
                    SERVER_ERROR ->
                    dark ? 0xff79c0ff : 0xff005cc5;
            case COMMENT -> dark ? 0xff8b949e : 0xff6a737d;
            case TAG -> dark ? 0xff7ee787 : 0xff22863a;
            case HEADER_VALUE, PUNCTUATION -> foreground;
        };
    }
}
