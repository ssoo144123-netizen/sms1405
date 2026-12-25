package com.example.smsapp;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.ContactsContract;
import android.provider.Telephony;
import android.telephony.SmsManager;
import android.text.InputType;
import android.text.method.LinkMovementMethod;
import android.text.util.Linkify;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;

/** برنامه‌ی مستقل پیامک: فهرست فرستنده‌ها، گفتگو، نوشتن، حذف، مسدودسازی، تماس و تم */
public class SmsMainActivity extends Activity {

    // رنگ‌های تم (از تنظیمات تم برنامه خوانده می‌شوند)
    static int BG, SURFACE, PRIMARY, TEXT, TEXT2, ACCENT;

    private static final String[] THEME_NAMES = {"نئون", "تاریک", "روشن", "سبز"};
    private static final int[][] THEMES = {
            // bg, surface, primary, text, text2, accent
            {0xFF0A0420, 0xFF1E1A33, 0xFF00F0FF, 0xFFEFFBFF, 0xFF9E9AB5, 0xFFFF2BD6},
            {0xFF121212, 0xFF1E1E1E, 0xFF8AB4F8, 0xFFEEEEEE, 0xFF9AA0A6, 0xFFF28B82},
            {0xFFF5F5F5, 0xFFFFFFFF, 0xFF1A73E8, 0xFF202124, 0xFF5F6368, 0xFFD93025},
            {0xFF0D1F16, 0xFF1B3324, 0xFF39FF14, 0xFFE8FFE8, 0xFF8FBF9F, 0xFFFFE600}
    };

    private static final int REQ_PERMS = 81, REQ_PICK = 85, REQ_ROLE = 83, REQ_WRITE = 86;
    private static final int SCREEN_LIST = 0, SCREEN_THREAD = 1, SCREEN_COMPOSE = 2;

    private FrameLayout content;
    private LinearLayout listArea;
    private int screen = SCREEN_LIST;
    private String threadSender;
    private EditText composeTo, composeBody;

    // اطلاعات یک‌بار خوانده‌شده، تا هنگام تایپ و اسکرول دوباره از گوشی پرسیده نشود
    private JSONArray msgs = new JSONArray();
    private HashSet<String> blockedKeys = new HashSet<>();
    private final HashMap<String, String> nameCache = new HashMap<>();

    // ------------------------------------------------------------------ تم

    private void loadTheme() {
        SharedPreferences p = getSharedPreferences("sms_theme", MODE_PRIVATE);
        int idx = p.getInt("theme", 0);
        if (idx < 0 || idx >= THEMES.length) idx = 0;
        int[] c = THEMES[idx];
        BG = c[0];
        SURFACE = c[1];
        PRIMARY = c[2];
        TEXT = c[3];
        TEXT2 = c[4];
        ACCENT = c[5];
    }

    private int currentThemeIndex() {
        return getSharedPreferences("sms_theme", MODE_PRIVATE).getInt("theme", 0);
    }

    private void chooseTheme() {
        new AlertDialog.Builder(this)
                .setTitle("تم برنامه")
                .setItems(THEME_NAMES, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        getSharedPreferences("sms_theme", MODE_PRIVATE).edit().putInt("theme", which).apply();
                        recreate();
                    }
                })
                .setNegativeButton("انصراف", null)
                .show();
    }

    // ------------------------------------------------------------------ چرخه‌ی برنامه

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        loadTheme();
        getWindow().getDecorView().setBackgroundColor(BG);
        content = new FrameLayout(this);
        content.setBackgroundColor(BG);
        setContentView(content);
        requestNeededPermissions();
        if (!handleIntent(getIntent())) showList();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        if (!handleIntent(i)) refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    public void onRequestPermissionsResult(int rc, String[] perms, int[] results) {
        super.onRequestPermissionsResult(rc, perms, results);
        refresh();
    }

    private void refresh() {
        if (screen == SCREEN_THREAD && threadSender != null) showThread(threadSender);
        else if (screen == SCREEN_LIST) showList();
    }

    private boolean handleIntent(Intent i) {
        if (i == null) return false;
        if (i.hasExtra("open_sender")) {
            showThread(i.getStringExtra("open_sender"));
            return true;
        }
        Uri d = i.getData();
        if (d != null && ("sms".equals(d.getScheme()) || "smsto".equals(d.getScheme())
                || "mms".equals(d.getScheme()) || "mmsto".equals(d.getScheme()))) {
            showCompose(d.getSchemeSpecificPart(), i.getStringExtra("sms_body"));
            return true;
        }
        return false;
    }

    /** خواندن یک‌باره‌ی پیامک‌ها و فهرست مسدودها */
    private void loadSnapshot() {
        msgs = SmsStore.inbox(this);
        HashSet<String> set = new HashSet<>();
        try {
            JSONArray arr = new JSONArray(getSharedPreferences("sms_store", MODE_PRIVATE).getString("blocked", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String k = SmsStore.tail(arr.optString(i));
                if (k != null) set.add(k);
            }
        } catch (Exception ignored) {
        }
        blockedKeys = set;
    }

    private boolean isBlockedSender(String sender) {
        String k = SmsStore.tail(sender);
        return k != null && blockedKeys.contains(k);
    }

    // ------------------------------------------------------------------ مجوزها و پیش‌فرض

    private boolean has(String p) {
        return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestNeededPermissions() {
        String[] all = {Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS,
                Manifest.permission.SEND_SMS, "android.permission.WRITE_SMS",
                Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE};
        ArrayList<String> missing = new ArrayList<>();
        for (String p : all) if (!has(p)) missing.add(p);
        if (!missing.isEmpty()) requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
    }

    private void requestDefault() {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                RoleManager rm = (RoleManager) getSystemService(ROLE_SERVICE);
                if (rm != null && !rm.isRoleHeld(RoleManager.ROLE_SMS)) {
                    startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_SMS), REQ_ROLE);
                }
            } else {
                Intent i = new Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT);
                i.putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, getPackageName());
                startActivity(i);
            }
        } catch (Exception e) {
            Toast.makeText(this, "تغییر پیامک‌رسان پیش‌فرض ممکن نشد", Toast.LENGTH_SHORT).show();
        }
    }

    private void deleteToast(int removed) {
        if (removed > 0) {
            Toast.makeText(this, "حذف شد (" + removed + " پیام)", Toast.LENGTH_SHORT).show();
        } else if (!SmsStore.isDefault(this)) {
            Toast.makeText(this, "حذف انجام نشد: اول این برنامه را پیامک‌رسان پیش‌فرض کنید", Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, "حذف انجام نشد؛ اجازه‌ی نوشتن پیامک را بدهید", Toast.LENGTH_LONG).show();
            requestPermissions(new String[]{"android.permission.WRITE_SMS"}, REQ_WRITE);
        }
    }

    // ------------------------------------------------------------------ عمل‌ها

    private void placeCall(String number) {
        Uri u = Uri.parse("tel:" + Uri.encode(number));
        Intent i = has(Manifest.permission.CALL_PHONE)
                ? new Intent(Intent.ACTION_CALL, u) : new Intent(Intent.ACTION_DIAL, u);
        try {
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "تماس انجام نشد", Toast.LENGTH_SHORT).show();
        }
    }

    private void send() {
        String to = composeTo.getText().toString().trim();
        String text = composeBody.getText().toString().trim();
        if (to.isEmpty() || text.isEmpty()) {
            Toast.makeText(this, "شماره و متن را وارد کنید", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            SmsManager sms = SmsManager.getDefault();
            sms.sendMultipartTextMessage(to, null, sms.divideMessage(text), null, null);
            SmsStore.insert(this, to, text, System.currentTimeMillis(), true);
            Toast.makeText(this, "پیامک ارسال شد", Toast.LENGTH_SHORT).show();
            if (threadSender != null) showThread(threadSender);
            else showList();
        } catch (SecurityException e) {
            Toast.makeText(this, "اجازه‌ی ارسال پیامک داده نشده است", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "ارسال انجام نشد: " + e.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
        }
    }

    private void pickContact() {
        Intent i = new Intent(Intent.ACTION_PICK, ContactsContract.Contacts.CONTENT_URI);
        i.setType(ContactsContract.Contacts.CONTENT_TYPE);
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            Toast.makeText(this, "برنامه‌ی مخاطبین پیدا نشد", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int rc, int res, Intent data) {
        super.onActivityResult(rc, res, data);
        if (rc == REQ_ROLE) {
            refresh();
            return;
        }
        if (rc != REQ_PICK || res != RESULT_OK || data == null || data.getData() == null) return;
        String id = null;
        Cursor cur = null;
        try {
            cur = getContentResolver().query(data.getData(), new String[]{ContactsContract.Contacts._ID},
                    null, null, null);
            if (cur != null && cur.moveToFirst()) id = cur.getString(0);
        } catch (Exception ignored) {
        } finally {
            if (cur != null) cur.close();
        }
        if (id == null || composeTo == null) return;
        Cursor pc = null;
        try {
            pc = getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    new String[]{ContactsContract.CommonDataKinds.Phone.NUMBER},
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID + "=?", new String[]{id}, null);
            if (pc != null && pc.moveToFirst()) composeTo.setText(pc.getString(0));
        } catch (Exception ignored) {
        } finally {
            if (pc != null) pc.close();
        }
    }

    // ------------------------------------------------------------------ نام مخاطب (با حافظه‌ی موقت)

    private String contactLabel(String number) {
        String name = nameCache.get(number);
        if (name == null) {
            name = "";
            if (has(Manifest.permission.READ_CONTACTS)) {
                Cursor cur = null;
                try {
                    cur = getContentResolver().query(
                            Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)),
                            new String[]{ContactsContract.PhoneLookup.DISPLAY_NAME}, null, null, null);
                    if (cur != null && cur.moveToFirst() && cur.getString(0) != null) name = cur.getString(0);
                } catch (Exception ignored) {
                } finally {
                    if (cur != null) cur.close();
                }
            }
            nameCache.put(number, name);
        }
        return name.isEmpty() ? number : name + "  " + number;
    }

    // ------------------------------------------------------------------ فهرست

    private void showList() {
        loadSnapshot();
        screen = SCREEN_LIST;
        threadSender = null;
        content.removeAllViews();
        LinearLayout box = vbox();
        box.setPadding(dp(14), dp(12), dp(14), dp(18));

        LinearLayout head = hrow();
        TextView title = text("پیامک‌ها", 20, PRIMARY);
        head.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(pill("🎨 تم", SURFACE, TEXT, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                chooseTheme();
            }
        }), wrapM(0));
        box.addView(head);

        box.addView(pill("✏ نوشتن پیامک جدید", PRIMARY, BG, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCompose("", null);
            }
        }), margin(8));
        if (!SmsStore.isDefault(this)) {
            box.addView(text("برای حذف و مسدود کردن واقعی پیامک، این برنامه باید پیامک‌رسان پیش‌فرض باشد.",
                    14, ACCENT), margin(8));
            box.addView(pill("تنظیم به‌عنوان پیامک‌رسان پیش‌فرض", SURFACE, TEXT, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    requestDefault();
                }
            }), margin(6));
        }
        final EditText search = field("جستجو در نام، شماره یا متن", InputType.TYPE_CLASS_TEXT, false);
        box.addView(search, margin(10));
        listArea = vbox();
        box.addView(listArea);
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence a, int b, int c, int d) { }
            @Override public void onTextChanged(CharSequence a, int b, int c, int d) { }
            @Override
            public void afterTextChanged(android.text.Editable e) {
                fillRows(e.toString());
            }
        });
        fillRows("");
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        content.addView(sv);
    }

    /** ردیف‌های فرستنده‌ها از داده‌ی همان لحظه (بدون خواندن دوباره‌ی گوشی) */
    private void fillRows(String query) {
        if (listArea == null) return;
        listArea.removeAllViews();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.getDefault());
        LinkedHashMap<String, String> senderOf = new LinkedHashMap<>();
        LinkedHashMap<String, Integer> count = new LinkedHashMap<>();
        LinkedHashMap<String, String> last = new LinkedHashMap<>();
        LinkedHashMap<String, String> blocked = new LinkedHashMap<>();
        for (int i = 0; i < msgs.length(); i++) {
            JSONObject o = msgs.optJSONObject(i);
            if (o == null) continue;
            String sender = o.optString("s");
            String body = o.optString("b");
            String key = SmsStore.tail(sender);
            if (key == null) key = sender;
            if (isBlockedSender(sender)) {
                if (!blocked.containsKey(key)) blocked.put(key, sender);
                continue;
            }
            if (!q.isEmpty() && !sender.toLowerCase(Locale.getDefault()).contains(q)
                    && !body.toLowerCase(Locale.getDefault()).contains(q)) continue;
            if (!senderOf.containsKey(key)) {
                senderOf.put(key, sender);
                count.put(key, 0);
                last.put(key, body);
            }
            count.put(key, count.get(key) + 1);
        }
        if (senderOf.isEmpty()) {
            listArea.addView(text(q.isEmpty() ? "هنوز پیامکی دریافت نشده است." : "نتیجه‌ای پیدا نشد.",
                    15, TEXT2), margin(8));
        }
        for (String key : senderOf.keySet()) {
            final String sender = senderOf.get(key);
            LinearLayout row = vbox();
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setBackground(round(SURFACE));
            row.addView(text(contactLabel(sender) + "  (" + count.get(key) + " پیام)", 15, PRIMARY));
            TextView preview = text(last.get(key), 13, TEXT2);
            preview.setMaxLines(1);
            row.addView(preview);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showThread(sender);
                }
            });
            listArea.addView(row, margin(8));
        }
        if (!blocked.isEmpty()) {
            listArea.addView(text("مسدودها", 15, ACCENT), margin(14));
            for (final String bs : blocked.values()) {
                LinearLayout brow = hrow();
                brow.setPadding(dp(12), dp(8), dp(12), dp(8));
                brow.setBackground(round(SURFACE));
                brow.addView(text(bs, 14, TEXT), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                brow.addView(pill("رفع مسدودی", PRIMARY, BG, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        SmsStore.setBlocked(SmsMainActivity.this, bs, false);
                        showList();
                    }
                }), wrapM(0));
                listArea.addView(brow, margin(6));
            }
        }
    }

    // ------------------------------------------------------------------ گفتگو

    private void showThread(final String sender) {
        loadSnapshot();
        screen = SCREEN_THREAD;
        threadSender = sender;
        content.removeAllViews();
        LinearLayout box = vbox();
        box.setPadding(dp(14), dp(12), dp(14), dp(18));
        box.addView(pill("← فهرست پیامک‌ها", SURFACE, TEXT, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showList();
            }
        }), wrapM(0));
        box.addView(text(contactLabel(sender), 18, PRIMARY), margin(8));

        boolean blocked = isBlockedSender(sender);
        LinearLayout actions = hrow();
        actions.addView(pill("📞 تماس", PRIMARY, BG, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                placeCall(sender);
            }
        }), wrapM(0));
        actions.addView(pill("✉ پاسخ", PRIMARY, BG, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCompose(sender, null);
            }
        }), wrapM(0));
        box.addView(actions, margin(8));
        LinearLayout actions2 = hrow();
        actions2.addView(pill(blocked ? "رفع مسدودی" : "مسدود کردن", SURFACE, TEXT, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SmsStore.setBlocked(SmsMainActivity.this, sender, !isBlockedSender(sender));
                showThread(sender);
            }
        }), wrapM(0));
        actions2.addView(pill("🗑 حذف گفتگو", SURFACE, ACCENT, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                deleteToast(SmsStore.deleteFrom(SmsMainActivity.this, sender));
                showList();
            }
        }), wrapM(0));
        box.addView(actions2, margin(6));

        String key = SmsStore.tail(sender);
        for (int i = 0; i < msgs.length(); i++) {
            JSONObject o = msgs.optJSONObject(i);
            if (o == null || key == null || !key.equals(SmsStore.tail(o.optString("s")))) continue;
            final long time = o.optLong("t");
            final String msgSender = o.optString("s");
            LinearLayout row = vbox();
            row.setPadding(dp(12), dp(8), dp(12), dp(8));
            row.setBackground(round(SURFACE));
            row.addView(text(JalaliUtil.dateTime(time), 12, TEXT2));
            TextView body = text(o.optString("b"), 15, TEXT);
            body.setTextIsSelectable(true);
            body.setLinkTextColor(PRIMARY);
            Linkify.addLinks(body, Linkify.WEB_URLS | Linkify.PHONE_NUMBERS | Linkify.EMAIL_ADDRESSES);
            body.setMovementMethod(LinkMovementMethod.getInstance());
            row.addView(body);
            row.addView(pill("🗑 حذف این پیام", SURFACE, ACCENT, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    deleteToast(SmsStore.deleteOne(SmsMainActivity.this, msgSender, time));
                    showThread(sender);
                }
            }), margin(6));
            box.addView(row, margin(8));
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        content.addView(sv);
    }

    // ------------------------------------------------------------------ نوشتن

    private void showCompose(String to, String body) {
        screen = SCREEN_COMPOSE;
        content.removeAllViews();
        LinearLayout box = vbox();
        box.setPadding(dp(14), dp(12), dp(14), dp(18));
        box.addView(pill("← بازگشت", SURFACE, TEXT, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (threadSender != null) showThread(threadSender);
                else showList();
            }
        }), wrapM(0));
        box.addView(text("پیامک جدید", 20, PRIMARY), margin(8));
        composeTo = field("شماره گیرنده", InputType.TYPE_CLASS_PHONE, false);
        composeTo.setText(to == null ? "" : to);
        box.addView(composeTo, margin(10));
        box.addView(pill("انتخاب از مخاطبین", SURFACE, TEXT, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickContact();
            }
        }), margin(6));
        composeBody = field("متن پیامک", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE, true);
        composeBody.setMinLines(4);
        composeBody.setGravity(Gravity.TOP | Gravity.START);
        if (body != null) composeBody.setText(body);
        box.addView(composeBody, margin(10));
        box.addView(pill("ارسال", PRIMARY, BG, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                send();
            }
        }), margin(10));
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        content.addView(sv);
    }

    // ------------------------------------------------------------------ ساخت نماها

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private LinearLayout vbox() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout hrow() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private TextView pill(String s, int bg, int fg, View.OnClickListener l) {
        TextView t = text(s, 14, fg);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        t.setBackground(round(bg));
        t.setOnClickListener(l);
        return t;
    }

    private GradientDrawable round(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(14));
        return g;
    }

    private EditText field(String hint, int type, boolean multi) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setTextColor(TEXT);
        e.setHintTextColor(TEXT2);
        e.setBackground(round(SURFACE));
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        if (!multi) e.setSingleLine(true);
        return e;
    }

    private LinearLayout.LayoutParams margin(int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.setMargins(0, dp(topDp), 0, 0);
        return p;
    }

    private LinearLayout.LayoutParams wrapM(int topDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.setMargins(dp(4), dp(topDp), dp(4), 0);
        return p;
    }
}
