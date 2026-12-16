package kr.stockdiary;

import android.view.*;
import android.widget.TextView;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
public class MainActivityTest {
    private View find(View root,String label) {
        if(root instanceof TextView && ((TextView)root).getText().toString().equals(label))return root;
        if(root instanceof ViewGroup) {ViewGroup group=(ViewGroup)root;for(int i=0;i<group.getChildCount();i++){View v=find(group.getChildAt(i),label);if(v!=null)return v;}}
        return null;
    }
    private android.widget.Spinner periodSpinner(View root) {
        if(root instanceof android.widget.Spinner) { android.widget.Spinner s=(android.widget.Spinner)root; for(int i=0;i<s.getCount();i++) if("오늘".equals(s.getItemAtPosition(i))) return s; }
        if(root instanceof ViewGroup) {ViewGroup group=(ViewGroup)root;for(int i=0;i<group.getChildCount();i++){android.widget.Spinner s=periodSpinner(group.getChildAt(i));if(s!=null)return s;}}
        return null;
    }
    @Test public void backKeepsTheAppAliveInTheBackground() {
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()) {
            controller.get().onBackPressed();
            assertFalse(controller.get().isFinishing());
        }
    }
    @Test public void periodRangesAlwaysEndToday() {
        java.time.LocalDate today=java.time.LocalDate.of(2026,10,20);
        assertArrayEquals(new String[]{"20261020","20261020"},MainActivity.periodRange("1d",today));
        assertArrayEquals(new String[]{"20261014","20261020"},MainActivity.periodRange("7d",today));
        assertArrayEquals(new String[]{"20251021","20261020"},MainActivity.periodRange("1y",today));
        assertArrayEquals(new String[]{"20211021","20261020"},MainActivity.periodRange("5y",today));
    }
    @Test public void savedPeriodIsShownAsComboAndRecomputedFromToday() {
        // 예전 버전이 저장한 시작·종료일은 무시한다.
        RuntimeEnvironment.getApplication().getSharedPreferences("MainActivity",0).edit().putString("from","20260101").putString("to","20260201").putString("period","1y").commit();
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper(2100,java.util.concurrent.TimeUnit.MILLISECONDS);
            View root=controller.get().getWindow().getDecorView(); find(root,"계좌 설정").performClick(); root=controller.get().getWindow().getDecorView();
            String[] range=MainActivity.periodRange("1y",java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")));
            assertNotNull(find(root,Numbers.date(range[0])+" ~ "+Numbers.date(range[1])));
            android.widget.Spinner combo=periodSpinner(root); assertNotNull(combo); assertEquals("최근 1년",combo.getSelectedItem());
            assertNull("날짜 버튼은 없다",find(root,"시작일  2026.01.01"));
            // 기간을 바꾸면 바로 가져오기를 시도한다. 인증키가 없으면 안내만 한다.
            combo.setSelection(2); org.robolectric.shadows.ShadowLooper.idleMainLooper();
            root=controller.get().getWindow().getDecorView();
            String[] week=MainActivity.periodRange("7d",java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")));
            assertNotNull(find(root,Numbers.date(week[0])+" ~ "+Numbers.date(week[1])));
            assertEquals("먼저 인증키를 저장해 주세요.",org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
            assertEquals("7d",RuntimeEnvironment.getApplication().getSharedPreferences("MainActivity",0).getString("period",""));
        }
    }
    @Test public void demoOverviewTradesJournalAndSettingsOpen() {
        RuntimeEnvironment.getApplication().deleteDatabase("diary.db");
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity=controller.get();
            // 시작 이미지가 2초 뒤 첫 화면으로 넘어간다.
            assertNull(find(activity.getWindow().getDecorView(),"단타의 여왕"));
            org.robolectric.shadows.ShadowLooper.idleMainLooper(2100,java.util.concurrent.TimeUnit.MILLISECONDS);
            View root=activity.getWindow().getDecorView(); assertNotNull(find(root,"단타의 여왕"));
            assertNotNull(find(root,"나의 투자 기록"));find(root,"샘플로 둘러보기").performClick();root=activity.getWindow().getDecorView();
            assertNotNull(find(root,"14,000원"));assertNotNull(find(root,"종목별 실현 손익"));assertNotNull(find(root,"19,350원"));find(root,"매매 짝").performClick();root=activity.getWindow().getDecorView();
            // 매매 짝은 그래프·남은 물량·완료된 짝 세 화면으로 나뉜다. 샘플에서는 실제 계좌를 조회하는 버튼이 없다.
            assertNull(find(root,"최신 거래 가져오기"));assertNull("그래프 화면에는 남은 물량 목록이 없다",find(root,"70,000원 × 5주    2026.09.30"));
            assertNotNull(find(root,"남은 1묶음 5주\n70,000원 × 5주"));
            find(root,"◀ 이전 체결").performClick();assertNotNull(find(root,"남은 2묶음 8주\n70,000원 × 5주\n68,000원 × 3주"));
            find(root,"남은 물량").performClick();root=activity.getWindow().getDecorView();
            assertNotNull(find(root,"70,000원 × 5주    2026.09.30"));assertNotNull(find(root,"기초 물량 추가"));assertNull(find(root,"◀ 이전 체결"));
            find(root,"완료된 짝").performClick();root=activity.getWindow().getDecorView();
            assertNotNull(find(root,"68,000 → 71,000 × 3주   +9,000원"));assertNull("다른 종목의 짝은 숨긴다",find(root,"200,000 → 195,000 × 1주   -5,000원"));
            find(root,"거래 내역").performClick();root=activity.getWindow().getDecorView();assertNotNull(find(root,"매수  ·  삼성전자"));
            find(root,"매매일지").performClick();root=activity.getWindow().getDecorView();assertNotNull(find(root,"삼성전자 · 2026.10.06"));
            find(root,"계좌 설정").performClick();root=activity.getWindow().getDecorView();assertNotNull(find(root,"새로고침 · 최신 체결 가져오기"));
        }
    }
}
