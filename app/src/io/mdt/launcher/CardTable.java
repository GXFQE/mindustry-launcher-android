package io.mdt.launcher;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/**
 * 卡片里的一张「条目表」：内置条目 + 用户新增条目，同一套行样式。
 *
 * <p>一行 =（可选）勾选序号 +「标题 / 副标题」+（只有用户新增的才有）右侧「移除」。
 * 勾选序号只在多选排序的表里出现（更新线路：勾的先后 = 尝试顺序，显示成「✓1」「✓2」）；
 * 证书表不排序，序号恒为 0。</p>
 *
 * <p>「信任的证书」与「更新线路」共用这一份 —— 两张卡的结构一样：
 * 内置的排在前面、删不掉；用户新增的排在后面、行尾一个移除按钮。</p>
 */
final class CardTable {

    /**
     * 一条：key = 身份（证书指纹 / 镜像前缀）；builtin = 内置（没有移除按钮）；
     * order = 勾选序号（0 = 没勾）。
     */
    static final class Entry {
        final String key;
        final CharSequence title;
        final CharSequence sub;
        final boolean builtin;
        final int order;

        Entry(String key, CharSequence title, CharSequence sub, boolean builtin, int order) {
            this.key = key == null ? "" : key;
            this.title = title == null ? "" : title;
            this.sub = sub;
            this.builtin = builtin;
            this.order = order;
        }

        Entry(String key, CharSequence title, CharSequence sub, boolean builtin) {
            this(key, title, sub, builtin, 0);
        }
    }

    /** 行上的两个动作；不用的那个留空实现。 */
    interface Listener {
        void onPick(String key);
        void onRemove(String key);
    }

    private CardTable() {}

    /**
     * 建一张表（外面用 {@link CardStack#wrap} 包成可滚动的正文）。
     *
     * @param pickable true = 行可点（回调 {@link Listener#onPick}）；false = 只读行（证书表）
     */
    static View build(Context c, List<Entry> entries, boolean pickable, final Listener listener) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        if (entries == null) return box;
        for (Entry e : entries) box.addView(row(c, e, pickable, listener));
        return box;
    }

    private static View row(Context c, final Entry e, boolean pickable,
                            final Listener listener) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        int pad = dp(c, 12);
        row.setPadding(pad, pad, pad, pad);

        int badge = dp(c, 18);
        if (e.order > 0) {
            // 勾上的行：圈 + 序号（自绘，不依赖字体有没有 ①②）。
            TextView num = new TextView(c);
            num.setText(String.valueOf(e.order));
            num.setTextSize(11);
            num.setTextColor(c.getResources().getColor(R.color.on_accent));
            num.setGravity(Gravity.CENTER);
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(c.getResources().getColor(R.color.accent));
            num.setBackground(dot);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(badge, badge);
            lp.rightMargin = dp(c, 8);
            lp.topMargin = dp(c, 2);
            num.setLayoutParams(lp);
            row.addView(num);
        } else {
            // 没勾的行：留同宽空位，标题上下对齐。
            View gap = new View(c);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(badge, badge);
            lp.rightMargin = dp(c, 8);
            gap.setLayoutParams(lp);
            row.addView(gap);
        }

        LinearLayout text = new LinearLayout(c);
        text.setOrientation(LinearLayout.VERTICAL);
        text.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView t = new TextView(c);
        t.setText(e.title);
        t.setTextSize(15);
        t.setTextColor(c.getResources().getColor(R.color.fg));
        text.addView(t);
        if (e.sub != null && e.sub.length() > 0) {
            TextView s = new TextView(c);
            s.setText(e.sub);
            s.setTextSize(12);
            s.setTextColor(c.getResources().getColor(R.color.fg_muted));
            text.addView(s);
        }
        row.addView(text);

        if (!e.builtin && listener != null) {
            TextView del = new TextView(c);
            del.setText(Trans.get(c, R.string.card_remove));
            del.setTextSize(14);
            del.setTextColor(c.getResources().getColor(R.color.accent));
            int dpad = dp(c, 10);
            del.setPadding(dpad, dpad, dpad, dpad);
            del.setGravity(Gravity.CENTER);
            int bg = selectableBg(c);
            if (bg != 0) del.setBackgroundResource(bg);
            del.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { listener.onRemove(e.key); }
            });
            row.addView(del);
        }

        if (pickable && listener != null) {
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { listener.onPick(e.key); }
            });
            int bg = selectableBg(c);
            if (bg != 0) row.setBackgroundResource(bg);
        }
        return row;
    }

    private static int selectableBg(Context c) {
        TypedValue tv = new TypedValue();
        if (c.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) {
            return tv.resourceId;
        }
        return 0;
    }

    private static int dp(Context c, int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }
}
