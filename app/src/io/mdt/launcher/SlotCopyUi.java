package io.mdt.launcher;

import android.app.Activity;
import android.view.View;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 跨槽复制的界面流程：**勾选条目 → 选合并方式 → 选目标槽 → 确认 → 后台复制 → 结果**。
 *
 * <p>四个内容页（模组 / 存档 / 地图 / 蓝图）共用这一个流程；它们只负责给自己那一行
 * 接上 {@link #open}。判据全在 {@link SlotCopy} —— 这里不做任何"能不能复制"的判断。
 */
final class SlotCopyUi {

    private SlotCopyUi() {}

    /** 入口：这一页的「复制到其他槽…」行 */
    static void open(final Activity a, final String fromSlot, final int kind) {
        final List<SlotCopy.Item> all = SlotCopy.items(a, fromSlot, kind);
        if (all.isEmpty()) {
            Toast.makeText(a, R.string.copy_no_items, Toast.LENGTH_SHORT).show();
            return;
        }
        final String[] titles = new String[all.size()];
        final String[] subs = new String[all.size()];
        for (int i = 0; i < all.size(); i++) {
            titles[i] = all.get(i).name;
            subs[i] = Util.formatSize(all.get(i).bytes);
        }
        // 模组页默认全勾（跨槽搬模组是"整套带走"的常见意图）；另外三类从零开始，
        // 与导出 / 删除那两条路的习惯一致。
        boolean[] preset = null;
        if (kind == SlotCopy.MODS) {
            preset = new boolean[all.size()];
            for (int i = 0; i < preset.length; i++) preset[i] = true;
        }
        BatchIo.pickMulti(a, R.string.copy_act_title, null,
                Trans.get(a, R.string.copy_pick_head_fmt, all.size()),
                titles, subs, null, null, R.string.copy_btn_fmt, 0, preset,
                new BatchIo.OnPickShare() {
                    @Override public void onPick(List<Integer> indexes, boolean share, CardStack card) {
                        List<SlotCopy.Item> picked = new ArrayList<>();
                        for (Integer i : indexes) {
                            if (i != null && i >= 0 && i < all.size()) picked.add(all.get(i));
                        }
                        modeStep(a, card, fromSlot, kind, picked);
                    }
                });
    }

    /**
     * 选合并方式（三种，与整槽写入**同一套** {@link SlotWrite} 语义、同一个选择器）。
     *
     * <p>复制没有"动手前自动备份"那一步 ⇒ `SlotModes` 把那条提示整行 GONE（中转站本身就是退路）。
     */
    static void modeStep(final Activity a, final CardStack card, final String fromSlot,
                         final int kind, final List<SlotCopy.Item> picked) {
        View form = a.getLayoutInflater().inflate(R.layout.dialog_slot_mode, null);
        final SlotModes modes = SlotModes.bind(a, form, SlotModes.CTX_COPY);
        card.push(Trans.get(a, R.string.copy_act_title), CardStack.wrap(a, form), card.back(),
                new CardStack.Btn(Trans.get(a, R.string.copy_mode_next), new Runnable() {
                    @Override public void run() {
                        pickTarget(a, card, fromSlot, kind, picked,
                                modes == null ? SlotWrite.UPDATE : modes.mode());
                    }
                }));
    }

    /** 选目标槽（源槽从候选里排除；归档槽不出现 —— 往里写没有意义） */
    static void pickTarget(final Activity a, final CardStack card, final String fromSlot,
                           final int kind, final List<SlotCopy.Item> picked, final int mode) {
        SlotOps.pickSlot(card, a, R.string.copy_pick_slot_title, null, true, fromSlot,
                new SlotOps.SlotPick2() {
                    @Override public void onPicked(CardStack stack, String toSlot) {
                        confirm(a, stack, fromSlot, toSlot, kind, picked, mode);
                    }
                });
    }

    /** 确认页：摊开"多少份 / 多少字节 / 撞名的那几份会怎么处理（按模式换一句）" */
    static void confirm(final Activity a, final CardStack card, final String fromSlot,
                        final String toSlot, final int kind, final List<SlotCopy.Item> picked,
                        final int mode) {
        final SlotCopy.Plan plan = SlotCopy.plan(a, fromSlot, toSlot, kind, picked, mode);
        if (plan.blocked != null) {
            card.push(Trans.get(a, R.string.copy_confirm_title_fmt, toSlot),
                    CardStack.text(a, SlotCopy.blockedText(a, plan.blocked)), card.back());
            return;
        }
        String msg;
        if (plan.mode == SlotWrite.REPLACE) {
            msg = Trans.get(a, R.string.copy_confirm_replace_fmt,
                    plan.count(), Util.formatSize(plan.bytes), plan.evict.size());
        } else if (plan.mode == SlotWrite.KEEP_OLD) {
            msg = Trans.get(a, R.string.copy_confirm_msg_fmt,
                    plan.count(), Util.formatSize(plan.bytes), plan.skip.size());
        } else {
            msg = Trans.get(a, R.string.copy_confirm_update_fmt,
                    plan.count(), Util.formatSize(plan.bytes), plan.replaced);
        }
        if (!plan.reject.isEmpty()) {
            msg = msg + "\n" + Trans.get(a, R.string.copy_confirm_reject_fmt, plan.reject.size());
        }
        card.pushMessage(Trans.get(a, R.string.copy_confirm_title_fmt, toSlot), msg,
                Trans.get(a, R.string.copy_ok), new Runnable() {
                    @Override public void run() {
                        // 显式点名：在匿名 Runnable 里裸写 run(...) 会绑到 Runnable.run() 自己
                        SlotCopyUi.run(a, card, plan);
                    }
                });
    }

    /** 后台复制：进度页就地顶替确认页，结果页用 {@code finish}（系统返回键 = 关窗，不再退回确认） */
    static void run(final Activity a, final CardStack card, final SlotCopy.Plan plan) {
        card.replace(Trans.get(a, R.string.copy_progress_title),
                Trans.get(a, R.string.copy_progress_fmt, plan.count(), plan.to));
        new Thread(new Runnable() {
            @Override public void run() {
                final Mods.PackResult r = SlotCopy.apply(a, plan);
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (Util.dead(a)) return;
                        String body = r.report(a) + "\n"
                                + Trans.get(a, R.string.copy_hint_fmt, plan.to);
                        card.finish(Trans.get(a, r.ok ? R.string.copy_result_title
                                : R.string.copy_failed_title), body, card.close());
                    }
                });
            }
        }).start();
    }
}
