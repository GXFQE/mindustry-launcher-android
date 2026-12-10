package io.mdt.launcher;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * 中转站列表的适配器（第 454 轮）：**类型图标 + 标题 + 徽标 + 副标题**。
 *
 * <p>为什么不复用 {@link MsavListAdapter}：那个是"标题 + 副标题 + 缩略图 / 勾选框"，
 *   中转站要的是"这是什么"的图标（13 份里模组、版本、地图以前长得一模一样），
 *   而且中转站的行是**静态**的（扫描一次就定稿），没有异步补副标题 / 缩略图那两条路。</p>
 *
 * <p>★ 行单击仍走页面自己的容器：与四个列表页一样，整页是 {@code ScrollView} +
 *   手工挂载的容器（没有 {@code ListView} 的 {@code OnItemClickListener}）。</p>
 */
final class TrashListAdapter extends BaseAdapter {

    /** 点整行（显示下标） */
    interface RowClick {
        void onRow(int i);
    }

    private final LayoutInflater inf;
    private final String[] titles;
    private final String[] subs;
    private final int[] icons;
    /** 徽标（null / 空 = 这一行不挂徽标） */
    private final String[] badges;

    TrashListAdapter(Context ctx, String[] titles, String[] subs, int[] icons, String[] badges) {
        this.inf = LayoutInflater.from(ctx);
        this.titles = titles;
        this.subs = subs;
        this.icons = icons;
        this.badges = badges;
    }

    @Override public int getCount() {
        return titles == null ? 0 : titles.length;
    }

    @Override public Object getItem(int i) {
        return titles == null ? null : titles[i];
    }

    @Override public long getItemId(int i) {
        return i;
    }

    /** 把整张列表填进容器（`ScrollView` 里的手工挂载，与 `MsavListAdapter.fillInto` 同一条路） */
    void fillInto(ViewGroup container, final RowClick click) {
        if (container == null) return;
        container.removeAllViews();
        for (int i = 0; i < getCount(); i++) {
            View row = getView(i, null, container);
            if (click != null) {
                final int idx = i;
                row.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { click.onRow(idx); }
                });
            }
            container.addView(row);
        }
    }

    @Override public View getView(int i, View convert, ViewGroup parent) {
        View v = convert != null ? convert : inf.inflate(R.layout.item_trash, parent, false);
        ImageView icon = (ImageView) v.findViewById(R.id.trash_icon);
        TextView title = (TextView) v.findViewById(R.id.trash_title);
        TextView sub = (TextView) v.findViewById(R.id.trash_sub);
        TextView badge = (TextView) v.findViewById(R.id.trash_badge);
        icon.setImageResource(icons != null && i < icons.length ? icons[i] : R.drawable.ic_zip);
        title.setText(titles == null || i >= titles.length || titles[i] == null ? "" : titles[i]);
        String s = subs != null && i < subs.length ? subs[i] : null;
        sub.setText(s == null ? "" : s);
        sub.setVisibility(s == null || s.isEmpty() ? View.GONE : View.VISIBLE);
        String b = badges != null && i < badges.length ? badges[i] : null;
        if (b == null || b.isEmpty()) {
            badge.setVisibility(View.GONE);
        } else {
            badge.setText(b);
            badge.setVisibility(View.VISIBLE);
        }
        return v;
    }
}
