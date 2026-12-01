package com.choi.todomemo;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 위젯의 ＋ 추가 — 홈 화면 위에서 바로 할 일을 한 줄 입력하는 가벼운 다이얼로그.
 * 저장하면 위젯 목록 맨 위에 바로 들어가고, 앱을 열 때 window.onWidgetAdd 로 넘어간다.
 */
public class WidgetQuickAddActivity extends Activity {

    private EditText input;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        float density = getResources().getDisplayMetrics().density;

        FrameLayout wrapper = new FrameLayout(this);
        int pad = Math.round(18 * density);
        wrapper.setPadding(pad, pad, pad, pad);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int cardPad = Math.round(16 * density);
        card.setPadding(cardPad, cardPad, cardPad, cardPad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFFFFFFF);
        bg.setCornerRadius(20 * density);
        card.setBackground(bg);

        TextView title = new TextView(this);
        title.setText("할 일 바로 추가");
        title.setTextColor(0xFF0F172A);
        title.setTextSize(16f);
        title.setTypeface(Typeface.DEFAULT_BOLD);

        input = new EditText(this);
        input.setHint("예) 우유 사기, 내일 3시 회의 준비");
        input.setHintTextColor(0xFF94A3B8);
        input.setTextColor(0xFF0F172A);
        input.setTextSize(16f);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        inLp.topMargin = Math.round(10 * density);
        input.setLayoutParams(inLp);
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                save();
                return true;
            }
            return false;
        });

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = Math.round(12 * density);
        row.setLayoutParams(rowLp);

        Button cancel = new Button(this);
        cancel.setText("취소");
        cancel.setAllCaps(false);
        cancel.setTextColor(0xFF64748B);
        cancel.setBackgroundColor(0x00000000);
        cancel.setOnClickListener(v -> finish());

        Button add = new Button(this);
        add.setText("추가");
        add.setAllCaps(false);
        add.setTextColor(0xFFFFFFFF);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(0xFF2563EB);
        pill.setCornerRadius(22 * density);
        add.setBackground(pill);
        int addPad = Math.round(18 * density);
        add.setPadding(addPad, 0, addPad, 0);
        add.setOnClickListener(v -> save());

        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, Math.round(44 * density));
        row.addView(cancel, btnLp);
        row.addView(add, btnLp);

        card.addView(title);
        card.addView(input);
        card.addView(row);
        wrapper.addView(card, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        setContentView(wrapper);

        input.requestFocus();
        input.postDelayed(() -> {
            try {
                InputMethodManager imm =
                        (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
                }
            } catch (Exception ignored) {
            }
        }, 120);
    }

    private void save() {
        String text = input == null ? "" : input.getText().toString().trim();
        if (text.isEmpty()) {
            Toast.makeText(this, "할 일을 입력해 주세요", Toast.LENGTH_SHORT).show();
            return;
        }
        TodoWidgetProvider.quickAdd(this, text);
        Toast.makeText(this, "위젯에 추가했어요 · 앱을 열면 목록에도 들어가요", Toast.LENGTH_SHORT).show();
        finish();
    }

    @Override
    public void onBackPressed() {
        super.onBackPressed();
    }
}
