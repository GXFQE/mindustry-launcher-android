package io.mdt.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.List;

/**
 * 筛选 / 排序的**第二级页**：单选（排序那一档问"按哪一项"）或多选（来源 / 类型 / 插件选项）。
 *
 * <p>★ 与第一级 {@link FilterDialog} 同一套行：控件在**左**、15sp、上下 6dp，标题一句、按钮一组。
 * 以前排序那一级走 {@code CardStack}、筛选那一级走 {@code BatchIo.pickMulti}（复选框在右、还多一行
 * 「共 N 份」），两页高度和控件位置都对不上 —— 现在只有这一份实现。</p>
 *
 * <p>★ 单选点一行就走（排序立刻生效）；多选勾完按「确定（N）」，一个都不勾 = 这一维不筛（调用方
 * 自己解释空表），「全选」一键勾满。</p>
 */
final class FilterPick {

    /** 选中结果（UI 线程回调），顺序与入参一致。 */
    interface OnPick {
        void onPick(List<Integer> indexes);
    }

    private FilterPick() { }

    /** 单选：勾一项、按「确定」才生效；取消 / 返回什么都不改。 */
    static void single(Activity a, CharSequence title, String[] opts, int preset,
                       OnPick cb, Runnable onCancel) {
        single(a, title, opts, preset, cb, onCancel, R.string.trash_filter_ok);
    }

    /** 同上，正按钮的文案由调用方给（排序那一级是「确定」，插件自己的页可能想换个词）。 */
    static void single(Activity a, CharSequence title, String[] opts, final int preset,
                       final OnPick cb, final Runnable onCancel, final int okRes) {
        if (a == null || opts == null || opts.length == 0) return;
        final boolean[] picked = {false};
        final LinearLayout box = column(a);
        final RadioGroup group = new RadioGroup(a);
        group.setOrientation(RadioGroup.VERTICAL);
        group.setLayoutParams(full());
        for (int i = 0; i < opts.length; i++) {
            RadioButton rb = new RadioButton(a);
            style(rb, opts[i]);
            rb.setId(1000 + i);
            if (i == preset) rb.setChecked(true);
            group.addView(rb, full());
        }
        box.addView(group);
        final AlertDialog[] holder = new AlertDialog[1];
        holder[0] = new AlertDialog.Builder(a)
                .setTitle(noEllipsis(title))
                .setView(wrap(a, box))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(okRes, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        int id = group.getCheckedRadioButtonId();
                        if (id < 0) return;                 // 没选 = 什么都不改
                        picked[0] = true;
                        List<Integer> one = new ArrayList<Integer>();
                        one.add(Integer.valueOf(id - 1000));
                        if (cb != null) cb.onPick(one);
                    }
                })
                .create();
        holder[0].setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface d) {
                if (!picked[0] && onCancel != null) onCancel.run();
            }
        });
        holder[0].show();
    }

    /** 多选：勾完按「确定（N）」；一个都不勾 = 空表（调用方解释成"这一维不筛"）。 */
    static void multi(Activity a, CharSequence title, String[] opts, boolean[] preset,
                      int okFmtRes, OnPick cb) {
        multi(a, title, opts, preset, okFmtRes, cb, null);
    }

    /** 同上；{@code onCancel} 在没勾就关掉（返回 / 取消）时跑一次。 */
    static void multi(Activity a, CharSequence title, String[] opts, boolean[] preset,
                      final int okFmtRes, final OnPick cb, final Runnable onCancel) {
        if (a == null || opts == null || opts.length == 0) return;
        final boolean[] picked = {false};
        final LinearLayout box = column(a);
        final List<CheckBox> checks = new ArrayList<CheckBox>();
        for (int i = 0; i < opts.length; i++) {
            CheckBox check = new CheckBox(a);
            style(check, opts[i]);
            check.setChecked(preset != null && i < preset.length && preset[i]);
            checks.add(check);
            box.addView(check, full());
        }
        final AlertDialog[] holder = new AlertDialog[1];
        holder[0] = new AlertDialog.Builder(a)
                .setTitle(noEllipsis(title))
                .setView(wrap(a, box))
                .setNegativeButton(R.string.cancel, null)
                .setNeutralButton(R.string.batch_export_all, null)
                .setPositiveButton(R.string.trash_filter_ok, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        picked[0] = true;
                        List<Integer> chosen = new ArrayList<Integer>();
                        for (int i = 0; i < checks.size(); i++) {
                            if (checks.get(i).isChecked()) chosen.add(Integer.valueOf(i));
                        }
                        if (cb != null) cb.onPick(chosen);
                    }
                })
                .create();
        holder[0].setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface d) {
                if (!picked[0] && onCancel != null) onCancel.run();
            }
        });
        holder[0].setOnShowListener(new DialogInterface.OnShowListener() {
            @Override public void onShow(DialogInterface d) {
                sync(holder[0], checks, okFmtRes);
                Button all = holder[0].getButton(DialogInterface.BUTTON_NEUTRAL);
                if (all != null) all.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        boolean every = true;
                        for (CheckBox check : checks) every &= check.isChecked();
                        for (CheckBox check : checks) check.setChecked(!every);
                        sync(holder[0], checks, okFmtRes);
                    }
                });
            }
        });
        for (final CheckBox check : checks) {
            check.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(CompoundButton v, boolean checked) {
                    sync(holder[0], checks, okFmtRes);
                }
            });
        }
        holder[0].show();
    }

    private static void sync(AlertDialog d, List<CheckBox> checks, int okFmtRes) {
        if (d == null) return;
        int n = 0;
        for (CheckBox check : checks) if (check.isChecked()) n++;
        Button pos = d.getButton(DialogInterface.BUTTON_POSITIVE);
        if (pos != null) pos.setText(Trans.get(d.getContext(), okFmtRes, n));
        Button neu = d.getButton(DialogInterface.BUTTON_NEUTRAL);
        if (neu != null) {
            neu.setText(Trans.get(d.getContext(),
                    n == checks.size() ? R.string.batch_export_none : R.string.batch_export_all));
        }
    }

    /** 行占满整宽：点行内右侧空白也算选中（与第一级一致）。 */
    private static LinearLayout.LayoutParams full() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private static LinearLayout column(Activity a) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(a, 18);
        box.setPadding(pad, dp(a, 6), pad, 0);
        return box;
    }

    private static View wrap(Activity a, LinearLayout box) {
        ScrollView sc = new ScrollView(a);
        sc.addView(box, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return sc;
    }

    private static void style(CompoundButton v, CharSequence label) {
        Activity a = (Activity) v.getContext();
        v.setText(label);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        v.setPadding(0, dp(a, 6), 0, dp(a, 6));
        v.setGravity(Gravity.CENTER_VERTICAL);
    }

    /** 标题不带省略号（插件声明的标题常以「…」收尾）。 */
    private static CharSequence noEllipsis(CharSequence s) {
        if (s == null) return "";
        String t = s.toString().trim();
        while (t.endsWith("…") || t.endsWith("...")) {
            t = t.substring(0, t.endsWith("...") ? t.length() - 3 : t.length() - 1).trim();
        }
        return t;
    }

    private static int dp(Activity a, int v) {
        return Math.round(v * a.getResources().getDisplayMetrics().density);
    }
}
