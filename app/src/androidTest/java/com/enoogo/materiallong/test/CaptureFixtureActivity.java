package com.enoogo.materiallong.test;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Standalone native fixture in the test APK; no target-app runtime is required. */
public class CaptureFixtureActivity extends Activity {
    private ScrollView scroll;
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.hasExtra("scrollY")) scroll.post(() -> scroll.scrollTo(0, intent.getIntExtra("scrollY", 0)));
        if (intent.hasExtra("duration")) {
            scroll.post(() -> {
                int end = scroll.getChildAt(0).getHeight() - scroll.getHeight();
                android.animation.ValueAnimator drag = android.animation.ValueAnimator.ofInt(0, end);
                drag.setDuration(intent.getIntExtra("duration", 2000));
                drag.setInterpolator(new android.view.animation.LinearInterpolator());
                drag.addUpdateListener(anim -> scroll.scrollTo(0, (Integer) anim.getAnimatedValue()));
                drag.start();
            });
        }
    }
    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getIntent().getBooleanExtra("guide", false)) {
            showGuide();
            return;
        }
        if (getIntent().getBooleanExtra("article", false)) {
            android.webkit.WebView web = new android.webkit.WebView(this);
            StringBuilder html = new StringBuilder("<meta name='viewport' content='width=device-width'><style>"
                + "body{margin:0;padding:36px 20px 40px;background:#fffcf2;color:#26344a}h3{color:#224483}"
                + "p{font:17px/1.55 sans-serif}section{border-bottom:1px solid #aaa}</style>");
            for (int i = 1; i <= 24; i++) {
                html.append("<section><h3>Article ").append(i).append(" / 24</h3><p>Chapter ")
                    .append(i).append(" · Page alignment, scrolling and overlap. ")
                    .append("A longer paragraph with a numbered final line. ".repeat(1 + i % 3))
                    .append("End ").append(i).append(".</p></section>");
            }
            web.loadDataWithBaseURL(null, html.toString(), "text/html", "UTF-8", null);
            setContentView(web);
            return;
        }
        if (getIntent().getBooleanExtra("chat", false)) {
            LinearLayout root = column();
            root.setFitsSystemWindows(true);
            root.setBackgroundColor(0xff192134);
            TextView title = label("离线测试 · 消息列表", 18, Color.WHITE, true);
            title.setGravity(android.view.Gravity.CENTER);
            root.addView(title, new LinearLayout.LayoutParams(-1, dp(56)));
            scroll = new ScrollView(this);
            LinearLayout messages = column();
            for (int i = 1; i <= 42; i++) {
                TextView item = label("Message " + i + " / 42\n" + "按顺序核对内容。".repeat(1 + i % 3), 16, Color.WHITE, false);
                item.setPadding(dp(12), dp(10), dp(12), dp(10));
                boolean left = i % 2 == 0;
                item.setBackgroundColor(left ? 0xff414d65 : 0xff285b62);
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(263), -2);
                p.gravity = left ? android.view.Gravity.START : android.view.Gravity.END;
                p.setMargins(dp(16), dp(8), dp(16), dp(8));
                messages.addView(item, p);
            }
            scroll.addView(messages);
            root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            TextView composer = label("输入框 · 只应在末尾出现一次", 16, 0xff222222, false);
            composer.setBackgroundColor(0xffdddddd);
            composer.setGravity(android.view.Gravity.CENTER);
            root.addView(composer, new LinearLayout.LayoutParams(-1, dp(64)));
            setContentView(root);
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding((int)(24 * density), (int)(24 * density), (int)(24 * density), (int)(24 * density));
        column.setBackgroundColor(Color.rgb(250, 248, 243));
        for (int index = 0; index < 28; index++) {
            if (getIntent().getBooleanExtra("animation", false) && index % 3 == 0) {
                View video = new View(this) {
                    final Paint paint = new Paint();
                    @Override protected void onDraw(Canvas canvas) {
                        paint.setColor(Color.rgb((int)(System.currentTimeMillis() / 90 % 180) + 40, 70, 120));
                        canvas.drawRect(0, 0, getWidth() / 2f, getHeight(), paint);
                        postInvalidateDelayed(90);
                    }
                };
                column.addView(video, new LinearLayout.LayoutParams(-1, (int)(110 * density)));
            }
            TextView section = new TextView(this);
            section.setText("Section " + (index + 1) + " / 28\n\nOffline capture test. Each section has a unique position.\n\nThis page contains generated content only.\n\nEnd marker: " + (index + 1));
            section.setTextSize(18f);
            section.setTextColor(Color.rgb(36, 39, 34));
            section.setPadding((int)(12 * density), (int)(20 * density), (int)(12 * density), (int)(20 * density));
            section.setBackgroundColor(index % 2 == 0 ? Color.rgb(229, 236, 248) : Color.WHITE);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.bottomMargin = (int)(16 * density);
            column.addView(section, params);
        }
        scroll = new ScrollView(this);
        scroll.addView(column);
        if (getIntent().getBooleanExtra("trace", false)) {
            scroll.setOnScrollChangeListener((view, x, y, oldX, oldY) ->
                android.util.Log.i("FixtureMotion", android.os.SystemClock.uptimeMillis() + " " + y));
        }
        if (getIntent().getBooleanExtra("chrome", false)) {
            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            TextView header = new TextView(this);
            header.setText("Fixed navigation\n\nGenerated scroll / dynamic content test");
            header.setTextSize(22); header.setPadding(24, 24, 24, 24);
            header.setBackgroundColor(Color.rgb(223, 233, 227));
            root.addView(header, new LinearLayout.LayoutParams(-1, (int)(150 * density)));
            root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
            TextView footer = new TextView(this);
            footer.setText("Fixed footer · retained once"); footer.setTextSize(18);
            footer.setBackgroundColor(Color.rgb(223, 233, 227));
            root.addView(footer, new LinearLayout.LayoutParams(-1, (int)(64 * density)));
            if (getIntent().getBooleanExtra("slidingSheet", false)) {
                // A panel consumes the initial drag and then animates offscreen.
                // Rows underneath are revealed, but the document hasn't moved yet.
                footer.getLayoutParams().height = dp(330);
                footer.setBackgroundColor(0xffee5578);
                footer.setText("Collapsible options panel");
                footer.setOnTouchListener((v, event) -> {
                    if (event.getActionMasked() == android.view.MotionEvent.ACTION_MOVE && !v.isSelected()) {
                        v.setSelected(true);
                        android.animation.ValueAnimator dismiss = android.animation.ValueAnimator.ofInt(dp(330), 0);
                        dismiss.setDuration(900);
                        dismiss.addUpdateListener(anim -> {
                            v.getLayoutParams().height = (Integer) anim.getAnimatedValue();
                            root.requestLayout();
                        });
                        dismiss.start();
                    }
                    return true;
                });
            } else if (getIntent().getBooleanExtra("collapseChrome", false)) {
                // Model a browser that changes the viewport during the first drag.
                // Independent of the scroll offset, both bars shrink in the same frame.
                footer.getLayoutParams().height = dp(150);
                footer.setBackgroundColor(Color.rgb(238, 85, 120));
                footer.setText("Transient toolbar");
                header.setText("First title\n\nExpanded header");
                scroll.getViewTreeObserver().addOnScrollChangedListener(new android.view.ViewTreeObserver.OnScrollChangedListener() {
                    boolean running;
                    @Override public void onScrollChanged() {
                        if (running || scroll.getScrollY() <= 0) return;
                        running = true;
                        android.animation.ValueAnimator animation = android.animation.ValueAnimator.ofFloat(0f, 1f);
                        animation.setDuration(480);
                        animation.addUpdateListener(anim -> {
                            float t = (float) anim.getAnimatedValue();
                            header.getLayoutParams().height = dp(150) - Math.round(dp(102) * t);
                            footer.getLayoutParams().height = dp(150) - Math.round(dp(150) * t);
                            header.setBackgroundColor(Color.rgb(223 - (int)(t * 160), 233, 227));
                            root.requestLayout();
                        });
                        animation.start();
                    }
                });
            } else if (getIntent().getBooleanExtra("hideFooter", false)) {
                // Keep both bars fully visible on edge-to-edge Android 15 windows.
                root.setFitsSystemWindows(true);
                footer.setText("First frame only");
                footer.setBackgroundColor(Color.rgb(238, 85, 120));
                scroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> {
                    if (y > 0) footer.setVisibility(View.GONE);
                });
            }
            setContentView(root);
        } else setContentView(scroll);
    }

    // Reproducible, offline Chinese page for the illustrated manual. The test APK
    // is separate from the app. The six cards and their numbers scroll together.
    private void showGuide() {
        LinearLayout root = column();
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(0xfff7f7fd);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        TextView title = label("长截图练习页", 20, 0xff202444, true);
        title.setPadding(dp(24), dp(18), dp(24), dp(18));
        title.setBackgroundColor(0xffe1e7ff);
        root.addView(title);
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout content = column();
        content.setPadding(dp(18), dp(18), dp(18), dp(8));
        String[][] tips = {
            {"选好第一行", "把想保留的第一行放在屏幕上方。等图片加载好，再开始滚动。"},
            {"留意右侧的紫线", "双击紫色短线开始。记住它的位置，截到一半也能双击原处结束。"},
            {"平稳地往下读", "自己滑动时，手指从屏幕中间往上划。可以接着再划，也可以停下来看一会儿。"},
            {"避开动态内容", "先暂停视频。遇到浮动工具栏，可以把截图范围缩到正文。"},
            {"检查接缝", "左右滑动可能会切到别的页面。预览时，按顺序检查每个编号是否只出现一次。"},
            {"保存长图", "确认最后一行完整，再裁掉多余的边缘。点保存，去相册查看导出的 PNG。"}
        };
        for (int i = 0; i < tips.length; ++i) {
            boolean blue = i % 2 == 0;
            LinearLayout card = column();
            card.setPadding(dp(22), dp(21), dp(22), dp(23));
            android.graphics.drawable.GradientDrawable background = new android.graphics.drawable.GradientDrawable();
            background.setCornerRadius(dp(22));
            background.setColor(blue ? 0xffe9edff : 0xffddf3eb);
            card.setBackground(background);
            card.addView(label("0" + (i + 1) + "   /   06", 14, blue ? 0xff4549a1 : 0xff166653, true));
            TextView heading = label(tips[i][0], 23, 0xff202444, true);
            heading.setPadding(0, dp(12), 0, dp(6));
            card.addView(heading);
            TextView body = label(tips[i][1], 17, 0xff394256, false);
            body.setLineSpacing(dp(4), 1f);
            card.addView(body);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.bottomMargin = dp(14);
            content.addView(card, params);
        }
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.getPaint().setFakeBoldText(bold);
        return view;
    }
}
