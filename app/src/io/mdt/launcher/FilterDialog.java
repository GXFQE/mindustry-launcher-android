package io.mdt.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 列表页的「筛选与排序」——**五个列表页共用的一张框**（地图 / 存档 / 模组 / 蓝图 / 中转站）。
 *
 * <p>排序是单选（点行换档，按「确定」才生效）；筛选是多选（勾上的都要同时满足，AND）。
 * 涉及「任一」的维度（来源、模组类型……）不在这层摊开 —— 那一行右边有一个**详情**按钮，
 * 点它由这一行自己开第二级（插件行就是插件自己的页），框本身只负责选中。</p>
 *
 * <p>两种行型都由宿主画：普通行 = 单选圈 / 方块 + 文字；带详情行 = 再多一个右侧「详情」按钮。
 * 插件只声明「这行是不是带详情」以及「点详情做什么」，不画控件。</p>
 *
 * <p>★ 点「详情」、或点一行**带详情的排序**（第 457 轮），就地开第二级而**不关这张框** ——
 * 二级页叠在上面，返回键回来还是这张框。带详情的排序由第二级自己应用，「确定」时不再提交它，
 * 免得同一档再跑一遍插件。</p>
 */
final class FilterDialog {

    /** 一个筛选行的最终状态（按「确定」时一次性提交）。 */
    interface Toggle {
        void apply(boolean checked);
    }

    private final Activity act;
    private final LinearLayout box;
    private final List<RadioButton> radios = new ArrayList<RadioButton>();
    private final List<Runnable> radioOn = new ArrayList<Runnable>();
    private final List<CheckBox> checks = new ArrayList<CheckBox>();
    private final List<Toggle> checkOn = new ArrayList<Toggle>();
    /** 每个排序行对应的「详情」；null = 普通行。选中带详情的行时就地开第二级，**不关这张框**。 */
    private final List<Runnable> radioDetail = new ArrayList<Runnable>();
    /** 排序已经由某一行的「详情」第二级应用过：确定时别再拿框里的旧单选覆盖它。 */
    private boolean sortFromDetail;
    /** 建框时每个勾选框的初值：确定时只提交**用户真改过**的那些 —— 详情页在框没关时改过的状态不能被旧显示值覆盖。 */
    private final List<Boolean> checkInit = new ArrayList<Boolean>();
    private Runnable after;
    private Runnable pending;
    private AlertDialog dialog;

    FilterDialog(Activity a, int titleRes) {
        this.act = a;
        box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(4), dp(20), dp(4));
        this.titleRes = titleRes;
    }

    private final int titleRes;

    /** 一段的小标题（「排序」/「筛选」）。 */
    FilterDialog section(int titleRes) {
        TextView tv = new TextView(act);
        tv.setText(Trans.get(act, titleRes));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextColor(act.getResources().getColor(R.color.fg_muted));
        tv.setPadding(0, dp(10), 0, dp(2));
        box.addView(tv);
        return this;
    }

    /** 一条 1dp 分隔线（排序段与筛选段之间）。 */
    FilterDialog gap() {
        View line = new View(act);
        line.setBackgroundColor(act.getResources().getColor(R.color.card_stroke));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        lp.topMargin = dp(6);
        lp.bottomMargin = dp(6);
        box.addView(line, lp);
        return this;
    }

    /** 排序行：单选。 */
    FilterDialog sort(CharSequence label, boolean checked, Runnable onSelect) {
        return sort(label, checked, onSelect, null);
    }

    /** 排序行：带「详情」（插件声明了 second level 才用；点详情叠一张二级页，返回回到这张框）。 */
    FilterDialog sort(CharSequence label, boolean checked, Runnable onSelect, Runnable detail) {
        RadioButton rb = new RadioButton(act);
        rb.setText(noEllipsis(label));
        rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        rb.setPadding(0, dp(6), 0, dp(6));
        rb.setChecked(checked);
        final int self = radios.size();
        final Runnable viaDetail = detail == null ? null : new Runnable() {
            @Override public void run() {
                sortFromDetail = true;          // 第二级自己会应用排序，确定时跳过
                detail.run();
            }
        };
        rb.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                for (int i = 0; i < radios.size(); i++) {
                    radios.get(i).setChecked(i == self);
                }
                if (viaDetail != null) viaDetail.run();
                else sortFromDetail = false;
            }
        });
        radios.add(rb);
        radioDetail.add(detail);
        radioOn.add(onSelect);
        box.addView(row(rb, viaDetail));
        return this;
    }

    /** 筛选行：普通多选。 */
    FilterDialog filter(CharSequence label, boolean checked, Toggle onToggle) {
        return filter(label, checked, onToggle, null);
    }

    /** 筛选行：带详情（插件注入的筛选 / 来源、类型这类要多值的维度）。 */
    FilterDialog filter(CharSequence label, boolean checked, Toggle onToggle, Runnable detail) {
        CheckBox cb = new CheckBox(act);
        cb.setText(noEllipsis(label));
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        cb.setPadding(0, dp(6), 0, dp(6));
        cb.setChecked(checked);
        checks.add(cb);
        checkInit.add(Boolean.valueOf(checked));
        checkOn.add(onToggle);
        box.addView(row(cb, detail));
        return this;
    }

    /** 全部行都提交完之后再跑一次（页面统一重画一次）。 */
    FilterDialog onApply(Runnable after) {
        this.after = after;
        return this;
    }

    void show() {
        ScrollView sc = new ScrollView(act);
        sc.addView(box);
        dialog = new AlertDialog.Builder(act)
                .setTitle(titleRes)
                .setView(sc)
                .setPositiveButton(R.string.trash_filter_ok, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        int picked = -1;
                        for (int i = 0; i < radios.size(); i++) {
                            if (radios.get(i).isChecked()) {
                                picked = i;
                                break;
                            }
                        }
                        final int radio = picked;
                        final boolean viaDetail = sortFromDetail
                                || (radio >= 0 && radio < radioDetail.size()
                                && radioDetail.get(radio) != null);
                        pending = new Runnable() {
                            @Override public void run() {
                                if (!viaDetail && radio >= 0 && radio < radioOn.size()) {
                                    Runnable r = radioOn.get(radio);
                                    if (r != null) r.run();
                                }
                                for (int i = 0; i < checks.size(); i++) {
                                    Toggle t = checkOn.get(i);
                                    boolean now = checks.get(i).isChecked();
                                    if (t != null && now != checkInit.get(i).booleanValue()) t.apply(now);
                                }
                                if (after != null) after.run();
                            }
                        };
                        dialog.dismiss();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface d) {
                final Runnable r = pending;
                pending = null;
                if (r == null) return;
                // ★ 再等一帧多（150 ms）才跑：插件 / 宿主自己的第二级要是也是个对话框，
                //   在 onDismiss 里同步建窗会和正在拆的这扇窗抢焦点（真机踩过：来源选择器不弹）。
                act.getWindow().getDecorView().postDelayed(r, 150);
            }
        });
        dialog.show();
    }

    /** 一行：左边控件占满，右边按需给一个「详情」按钮。 */
    private View row(View control, final Runnable detail) {
        LinearLayout line = new LinearLayout(act);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.addView(control, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (detail != null) {
            TextView btn = new TextView(act);
            btn.setText(Trans.get(act, R.string.filter_detail));
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            btn.setTextColor(act.getResources().getColor(R.color.accent));
            btn.setPadding(dp(12), dp(8), dp(4), dp(8));
            btn.setGravity(Gravity.CENTER);
            btn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    // ★ 第 456 轮：详情**不关这张框**——二级页（选择器 / 插件自己的页）叠在上面，
                    //   返回键回来还是这张筛选框，而不是一路退到列表。
                    detail.run();
                }
            });
            line.addView(btn);
        }
        return line;
    }

    private int dp(int v) {
        return Math.round(v * act.getResources().getDisplayMetrics().density);
    }

    /** 行标题不带省略号（插件声明的标题常以「…」收尾；这里只用于列表行，不动插件自己的二级页）。 */
    private static CharSequence noEllipsis(CharSequence s) {
        if (s == null) return "";
        String t = s.toString().trim();
        while (t.endsWith("…") || t.endsWith("...")) {
            t = t.substring(0, t.endsWith("...") ? t.length() - 3 : t.length() - 1).trim();
        }
        return t;
    }
}
