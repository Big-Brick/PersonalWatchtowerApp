package ua.bigbrick.watchtower;

import android.content.Context;
import android.net.Uri;
import android.text.SpannableStringBuilder;
import android.text.style.URLSpan;
import android.text.util.Linkify;
import android.widget.TextView;
import io.noties.markwon.Markwon;
import io.noties.markwon.SoftBreakAddsNewLinePlugin;
import io.noties.markwon.core.CorePlugin;
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin;
import io.noties.markwon.linkify.LinkifyPlugin;

final class NewsMarkdown {
    private final Markwon renderer;

    NewsMarkdown(Context context) {
        // Keep card taps and Android's native selection / note action mode.
        renderer = Markwon.builderNoCore(context)
                .usePlugin(CorePlugin.create().hasExplicitMovementMethod(true))
                .usePlugin(SoftBreakAddsNewLinePlugin.create())
                .usePlugin(StrikethroughPlugin.create())
                .usePlugin(LinkifyPlugin.create(Linkify.WEB_URLS))
                .build();
    }

    private SpannableStringBuilder render(String source) {
        SpannableStringBuilder text = new SpannableStringBuilder(renderer.toMarkdown(source));
        for (URLSpan link : text.getSpans(0, text.length(), URLSpan.class)) {
            Uri uri = Uri.parse(link.getURL());
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getHost().isEmpty()) {
                text.removeSpan(link);
            }
        }
        return text;
    }

    boolean preview(TextView view, String source) {
        // Truncate only after parsing, so the boundary cannot split Markdown syntax.
        SpannableStringBuilder text = render(source);
        boolean capped = text.length() > 350;
        if (capped) {
            int end = Character.isHighSurrogate(text.charAt(349)) ? 349 : 350;
            text.delete(end, text.length()).append('…');
        }
        renderer.setParsedMarkdown(view, text);
        return capped;
    }

    void article(TextView view, String source) {
        view.setTextIsSelectable(true);
        renderer.setParsedMarkdown(view, render(source));
        // Selectable TextViews use this mask to dispatch taps to ClickableSpans.
        // Set it last so platform auto-linking doesn't replace Markdown link targets.
        view.setAutoLinkMask(Linkify.WEB_URLS);
    }
}
