package com.tree.moontransit;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.DatePicker;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/** 月球中天查询：显示所选日期及其下一天的同符/反符时段。经度可自动定位或手动设置。 */
public class MainActivity extends Activity {
    private static final ZoneId BJT = ZoneId.of("Asia/Shanghai");
    private static final double DEFAULT_LON = 113.938166;
    private static final String PREF = "moontransit";
    private static final String KEY_LON = "longitude";
    private static final int REQ_LOC = 7;

    private MoonSolver solver;
    private SharedPreferences prefs;
    private double longitude;
    private String lonSource = "默认值";
    private SimpleDateFormat fmt;

    private EditText dateInput;
    private TextView metaText;
    private TextView lonText;
    private LinearLayout cards;
    private LocationManager locManager;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean locating = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);
        fmt.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        prefs = getSharedPreferences(PREF, Context.MODE_PRIVATE);
        longitude = prefs.getFloat(KEY_LON, (float) DEFAULT_LON);

        try {
            solver = new MoonSolver(this);
        } catch (Exception e) {
            setContentView(errorView("数据表读取失败：" + e.getMessage()));
            return;
        }
        setContentView(buildUi());
        dateInput.setText(LocalDate.now(BJT).toString());
        updateMeta();

        // 启动即定位；失败或拒绝时保持默认值
        requestLocation();
        render(LocalDate.now(BJT));
    }

    private View buildUi() {
        int pad = dp(16);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#F2F5F8"));
        root.setPadding(pad, dp(24), pad, pad);

        TextView title = new TextView(this);
        title.setText("月球中天 · 同符 / 反符时段");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTextColor(Color.parseColor("#16324F"));
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        metaText = new TextView(this);
        metaText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        metaText.setTextColor(Color.parseColor("#6B7C8F"));
        metaText.setGravity(Gravity.CENTER);
        metaText.setPadding(0, dp(4), 0, dp(8));
        root.addView(metaText);

        lonText = new TextView(this);
        lonText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        lonText.setTextColor(Color.parseColor("#2E6FA7"));
        lonText.setGravity(Gravity.CENTER);
        lonText.setPadding(0, dp(2), 0, dp(10));
        root.addView(lonText);

        // 日期 + 查询
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dateInput = new EditText(this);
        dateInput.setHint("YYYY-MM-DD");
        dateInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        dateInput.setFocusable(false);
        dateInput.setClickable(true);
        dateInput.setPadding(dp(12), dp(12), dp(12), dp(12));
        dateInput.setBackgroundColor(Color.WHITE);
        dateInput.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        dateInput.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickDate(); }
        });
        bar.addView(dateInput);
        Button query = button("查询", "#2E6FA7", dp(84));
        query.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onQuery(); }
        });
        LinearLayout.LayoutParams bp = (LinearLayout.LayoutParams) query.getLayoutParams();
        bp.setMarginStart(dp(8));
        query.setLayoutParams(bp);
        bar.addView(query);
        root.addView(bar);

        // 操作行：三按钮等宽均分，避免小屏溢出
        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setPadding(0, dp(10), 0, 0);
        Button setLon = button("设置经度", "#546E7A", 0);
        setLon.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showLonDialog(); }
        });
        tools.addView(setLon, equalCol(0));
        Button locate = button("重新定位", "#546E7A", 0);
        locate.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { requestLocation(); }
        });
        tools.addView(locate, equalCol(1));
        Button today = button("查询今天", "#2E6FA7", 0);
        today.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                LocalDate t = LocalDate.now(BJT);
                dateInput.setText(t.toString());
                render(t);
            }
        });
        tools.addView(today, equalCol(2));
        root.addView(tools);

        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        cards = new LinearLayout(this);
        cards.setOrientation(LinearLayout.VERTICAL);
        cards.setPadding(0, dp(16), 0, dp(16));
        scroll.addView(cards);
        root.addView(scroll);
        return root;
    }

    /** 操作行按钮：等宽三列，列间留 8dp。 */
    private LinearLayout.LayoutParams equalCol(int index) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (index > 0) p.setMarginStart(dp(8));
        return p;
    }

    private Button button(String text, String color, int width) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(color));
        bg.setCornerRadius(dp(6));
        b.setBackground(bg);
        b.setLayoutParams(new LinearLayout.LayoutParams(width,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return b;
    }

    private void updateMeta() {
        lonText.setText(String.format(Locale.CHINA, "东经 %.6f°　来源：%s", longitude, lonSource));
        metaText.setText(String.format(Locale.CHINA, "北京时间 UTC+8 · 数据 %s 至 %s",
                MoonSolver.DATA_START, MoonSolver.DATA_END));
    }

    private void refresh() {
        updateMeta();
        try { render(LocalDate.parse(dateInput.getText().toString().trim())); }
        catch (Exception e) { render(LocalDate.now(BJT)); }
    }

    private void pickDate() {
        LocalDate cur;
        try { cur = LocalDate.parse(dateInput.getText().toString().trim()); }
        catch (Exception e) { cur = LocalDate.now(BJT); }
        DatePickerDialog dlg = new DatePickerDialog(this,
                new DatePickerDialog.OnDateSetListener() {
                    @Override
                    public void onDateSet(DatePicker view, int y, int m, int d) {
                        dateInput.setText(String.format(Locale.CHINA, "%04d-%02d-%02d", y, m + 1, d));
                        onQuery();
                    }
                }, cur.getYear(), cur.getMonthValue() - 1, cur.getDayOfMonth());
        dlg.getDatePicker().setMinDate(dateToUtcMs(MoonSolver.DATA_START));
        dlg.getDatePicker().setMaxDate(dateToUtcMs(MoonSolver.DATA_END));
        dlg.setTitle("选择日期");
        dlg.show();
    }

    private void onQuery() {
        String text = dateInput.getText().toString().trim();
        try {
            LocalDate d = LocalDate.parse(text);
            if (d.isBefore(MoonSolver.DATA_START) || d.isAfter(MoonSolver.DATA_END)) {
                Toast.makeText(this, "日期超出数据范围（" + MoonSolver.DATA_START + " 至 "
                        + MoonSolver.DATA_END + "）", Toast.LENGTH_LONG).show();
                return;
            }
            render(d);
        } catch (Exception e) {
            Toast.makeText(this, "日期格式应为 YYYY-MM-DD", Toast.LENGTH_SHORT).show();
        }
    }

    private void render(LocalDate day) {
        cards.removeAllViews();
        MoonSolver.Result r = solver.query(day, longitude);
        cards.addView(cardView("当天 · " + day + "（" + weekday(day) + "）", r, "#16324F"));
        LocalDate next = day.plusDays(1);
        MoonSolver.Result r2 = solver.query(next, longitude);
        cards.addView(cardView("下一天 · " + next + "（" + weekday(next) + "）", r2, "#3B5A78"));
    }

    private View cardView(String heading, MoonSolver.Result r, String headingColor) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadius(dp(10));
        card.setBackground(bg);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(14));
        card.setLayoutParams(lp);

        TextView h = new TextView(this);
        h.setText(heading);
        h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        h.setTextColor(Color.parseColor(headingColor));
        h.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        card.addView(h);

        card.addView(section("同符时段", "#0B6E6E"));
        if (Double.isNaN(r.v[0])) {
            card.addView(line("当天无同符时刻，请查询下一天。", Color.parseColor("#8A6D1F"), false));
        } else {
            card.addView(timeLine("同符时刻　", r.v[0], Color.parseColor("#243746"), Color.parseColor("#0FA3A3")));
            card.addView(timeLine("同符开始　", r.v[1], Color.parseColor("#46647A"), Color.parseColor("#0FA3A3")));
            card.addView(timeLine("同符结束　", r.v[2], Color.parseColor("#46647A"), Color.parseColor("#0FA3A3")));
            card.addView(line("时段长度　" + duration(r.v[1], r.v[2]), Color.parseColor("#7A8B99"), true));
        }
        card.addView(section("反符时段", "#9A5B12"));
        if (Double.isNaN(r.v[3])) {
            card.addView(line("当天无反符时刻，请查询下一天。", Color.parseColor("#8A6D1F"), false));
        } else {
            card.addView(timeLine("反符时刻　", r.v[3], Color.parseColor("#243746"), Color.parseColor("#D98A2E")));
            card.addView(timeLine("反符开始　", r.v[4], Color.parseColor("#46647A"), Color.parseColor("#D98A2E")));
            card.addView(timeLine("反符结束　", r.v[5], Color.parseColor("#46647A"), Color.parseColor("#D98A2E")));
            card.addView(line("时段长度　" + duration(r.v[4], r.v[5]), Color.parseColor("#7A8B99"), true));
        }
        return card;
    }

    private TextView section(String text, String color) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        v.setTextColor(Color.parseColor(color));
        v.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        v.setPadding(0, dp(10), 0, dp(2));
        return v;
    }

    /** 时间行：只把 HH:mm:ss 部分加粗、加亮，日期部分维持原样。 */
    private TextView timeLine(String label, double epochSec, int baseColor, int timeColor) {
        String text = label + stamp(epochSec);
        SpannableString sp = new SpannableString(text);
        int from = text.length() - 8;   // "yyyy-MM-dd HH:mm:ss" 中时间部分固定 8 字符
        sp.setSpan(new StyleSpan(Typeface.BOLD), from, text.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sp.setSpan(new ForegroundColorSpan(timeColor), from, text.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView v = new TextView(this);
        v.setText(sp);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        v.setTextColor(baseColor);
        v.setTypeface(Typeface.MONOSPACE);
        v.setPadding(0, dp(2), 0, dp(2));
        return v;
    }

    private TextView line(String text, int color, boolean mono) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        v.setTextColor(color);
        v.setPadding(0, dp(2), 0, dp(2));
        if (mono) v.setTypeface(Typeface.MONOSPACE);
        return v;
    }

    private String stamp(double epochSec) {
        return fmt.format(new Date((long) Math.round(epochSec) * 1000L));
    }

    private String duration(double a, double b) {
        long s = Math.max(0L, (long) Math.round(b - a));
        return String.format(Locale.CHINA, "%d 小时 %02d 分 %02d 秒", s / 3600, (s % 3600) / 60, s % 60);
    }

    private String weekday(LocalDate d) {
        String[] names = {"一", "二", "三", "四", "五", "六", "日"};
        return "周" + names[d.getDayOfWeek().getValue() - 1];
    }

    private long dateToUtcMs(LocalDate d) {
        return d.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli();
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }

    private View errorView(String msg) {
        TextView v = new TextView(this);
        v.setText(msg);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(24), dp(48), dp(24), dp(24));
        return v;
    }

    // ---- 经度：手动设置与自动定位 ----

    private void showLonDialog() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED);
        input.setText(String.format(Locale.CHINA, "%.6f", longitude));
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this)
                .setTitle("手动设置经度")
                .setMessage("东经为正，西经为负（例如 113.938166 或 -74.006）\n设置后将保存为默认值")
                .setView(input)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        try {
                            double v = Double.parseDouble(input.getText().toString().trim());
                            if (v < -180 || v > 180) throw new NumberFormatException();
                            longitude = v;
                            lonSource = "手动设置";
                            prefs.edit().putFloat(KEY_LON, (float) v).apply();
                            refresh();
                            Toast.makeText(MainActivity.this, "经度已保存为默认值", Toast.LENGTH_SHORT).show();
                        } catch (Exception e) {
                            Toast.makeText(MainActivity.this, "经度应为 -180 至 180 的数字", Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void requestLocation() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOC);
            return;
        }
        doLocate();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req == REQ_LOC) {
            boolean ok = false;
            for (int r : grants) if (r == PackageManager.PERMISSION_GRANTED) ok = true;
            if (ok) doLocate();
            else { lonSource = "默认值（定位权限被拒）"; refresh(); }
        }
    }

    @SuppressWarnings("MissingPermission")
    private void doLocate() {
        locManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        if (locManager == null) { failLocate(); return; }
        Location best = null;
        for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                Location l = locManager.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            } catch (Exception ignored) { }
        }
        if (best != null) {
            applyLocation(best);
        } else {
            lonSource = "默认值（暂未获取位置）";
            refresh();
            // 等待一次新鲜定位（最多 12 秒）
            try {
                for (String p : new String[]{LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER}) {
                    if (locManager.isProviderEnabled(p)) {
                        locManager.requestSingleUpdate(p, new LocationListener() {
                            @Override public void onLocationChanged(Location l) { applyLocation(l); }
                            @Override public void onStatusChanged(String s, int i, android.os.Bundle b) { }
                            @Override public void onProviderEnabled(String s) { }
                            @Override public void onProviderDisabled(String s) { }
                        }, main.getLooper());
                        main.postDelayed(new Runnable() {
                            @Override public void run() {
                                if (locating) { locating = false; lonSource = "默认值（定位超时）"; refresh(); }
                            }
                        }, 12000);
                        locating = true;
                        break;
                    }
                }
            } catch (Exception e) { failLocate(); }
        }
    }

    private void applyLocation(Location l) {
        locating = false;
        longitude = l.getLongitude();
        lonSource = "当前位置";
        // 自动定位只用于显示与当次计算，不覆盖用户手动保存的默认值
        refresh();
        Toast.makeText(this, String.format(Locale.CHINA, "已获取当前位置经度 %.6f°", longitude),
                Toast.LENGTH_SHORT).show();
    }

    private void failLocate() {
        lonSource = "默认值（定位失败）";
        refresh();
    }
}
