package kr.stockdiary;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.text.*;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.io.*;

public class MainActivity extends Activity {
    private final int BG=Color.rgb(16,24,32), PANEL=Color.rgb(27,38,48), TEXT=Color.rgb(238,244,248), MUTED=Color.rgb(161,176,189), GREEN=Color.rgb(122,226,182), RED=Color.rgb(255,145,145);
    private LinearLayout root,content,nav;
    private DiaryDb db; private Secrets secrets;
    private static final String[] PERIODS={"1d","3d","7d","15d","30d","1y","2y","3y","5y"};
    private static final String[] PERIOD_LABELS={"오늘","최근 3일","최근 7일","최근 15일","최근 30일","최근 1년","최근 2년","최근 3년","최근 5년"};
    private String scope="unlinked",period="30d",from,to;
    private int tab=0; private boolean busy=false; private boolean mock=false;
    /** 매매 짝 그래프에서 완료된 짝을 숨길지. */
    private boolean hideDone;
    /** 매매 짝의 종목 목록에 물량이 남지 않은 종목도 넣을지. 기본은 뺀다. */
    private boolean showSold;
    /** 매매 짝 탭 안의 화면: 0 그래프, 1 남은 물량, 2 완료된 짝. */
    private int lotView;
    private KiwoomApi activeApi; private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final String SYNCING="키움에서 내역을 가져오는 중…";
    private String notice="",step="",busyTitle=SYNCING,exportData,chartCode="",cursorFill="";
    /** 현재가 캐시(종목코드 → 가격·조회 시각). 토큰은 메모리에만 둔다. */
    private final Map<String,BigDecimal> quotes=new HashMap<>(); private final Map<String,Long> quoteAt=new HashMap<>();
    private final Set<String> quoteLoading=new HashSet<>();
    private QuoteClient quoteClient=newQuoteClient();
    private String quoteScope=""; private long quoteGeneration;
    private LotChart visibleQuoteChart; private TextView visibleQuoteLine; private String visibleQuoteCode="";
    private boolean quoteVisible;
    private final Handler quoteHandler=new Handler(Looper.getMainLooper());
    private final Runnable quoteTick=()->{if(quoteVisible && visibleQuoteChart!=null)showQuote(visibleQuoteChart,visibleQuoteLine,visibleQuoteCode,true);};
    private static final long QUOTE_INTERVAL=10_000;
    /**
     * 현재가는 KRX와 NXT를 합친 통합 시세로 조회한다. KRX만 보면 장 시작 전(08:00~08:50)과 마감 후(15:30~20:00)에
     * NXT에서 움직인 가격이 빠져 영웅문의 현재가와 어긋난다. 통합 시세가 없는 종목만 KRX로 다시 묻는다.
     */
    private final QuoteMarket quoteMarket=QuoteMarket.SOR;
    /** 현재가를 실제로 받아 온 거래소 이름(요청 종목코드 → 표시 이름). */
    private final Map<String,String> quoteFrom=new HashMap<>();
    private final ExecutorService quoteWorker=Executors.newSingleThreadExecutor();
    private final ExecutorService ipWorker=Executors.newSingleThreadExecutor();
    private String publicIp="",ipStatus="IP 확인을 눌러 조회하세요.";private boolean ipLoading;
    private TextView ipView;private Button ipCheckButton,ipCopyButton;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state); getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        db=new DiaryDb(this); secrets=new Secrets(this);
        scope=getPreferences(0).getString("scope","unlinked"); mock=getPreferences(0).getBoolean("mock",false);
        // 기간만 저장하고 날짜는 열 때마다 오늘 기준으로 다시 계산한다.
        period=getPreferences(0).getString("period",period); if(!Arrays.asList(PERIODS).contains(period)) period="30d"; applyPeriod();
        chartCode=getPreferences(0).getString("chartCode",""); hideDone=getPreferences(0).getBoolean("hideDone",false); showSold=getPreferences(0).getBoolean("showSold",false);
        lotView=Math.max(0,Math.min(2,getPreferences(0).getInt("lotView",0)));
        if(state!=null) { tab=state.getInt("tab",0); chartCode=state.getString("chartCode",chartCode); cursorFill=state.getString("cursorFill",""); }
        if(state==null) splash(); else render();
    }
    /** 앱을 처음 열 때 시작 이미지를 2초 보여 준다. 화면 비율이 달라도 찌그러지지 않게 가운데를 채워 자른다. 누르면 바로 넘어간다. */
    private void splash() {
        // 글자("단타의 여왕")는 이미지에 미리 새겨 두었다(원본 사진: docs/splash-source.jpg).
        ImageView image=new ImageView(this); image.setImageResource(R.drawable.splash); image.setScaleType(ImageView.ScaleType.CENTER_CROP); image.setBackgroundColor(BG);
        setContentView(image);
        Runnable next=()->{ if(!isFinishing() && !isDestroyed() && root==null) render(); };
        image.setOnClickListener(v->next.run()); image.postDelayed(next,2000);
    }
    /** 계좌 설정 탭으로 들어올 때마다 조회 기간을 오늘 기준으로 다시 계산한다(자정을 넘긴 경우). */
    private void openTab(int next) {
        if(next==4) applyPeriod();
        tab=next; render();
    }
    @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); b.putInt("tab",tab); b.putString("chartCode",chartCode); b.putString("cursorFill",cursorFill); }
    /** 뒤로가기는 앱을 끝내지 않고 홈 버튼처럼 뒤로 보낸다. 화면과 진행 중인 가져오기가 그대로 남는다. */
    @SuppressWarnings("deprecation") @Override public void onBackPressed() { moveTaskToBack(true); }
    @Override protected void onResume() { super.onResume();quoteVisible=true;if(visibleQuoteChart!=null)quoteHandler.post(quoteTick); }
    @Override protected void onPause() { quoteVisible=false;quoteHandler.removeCallbacks(quoteTick);super.onPause(); }
    @Override protected void onDestroy() { quoteHandler.removeCallbacks(quoteTick); if(activeApi!=null) activeApi.cancel(); worker.execute(db::close); worker.shutdown(); quoteWorker.shutdownNow();ipWorker.shutdownNow(); super.onDestroy(); }
    private int dp(int n) { return (int)(getResources().getDisplayMetrics().density*n+.5f); }
    private GradientDrawable shape(int color,int radius) { GradientDrawable d=new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d; }
    private LinearLayout column() { LinearLayout v=new LinearLayout(this); v.setOrientation(LinearLayout.VERTICAL); return v; }
    private TextView text(String s,int size,int color) { TextView t=new TextView(this); t.setText(s); t.setTextSize(size); t.setTextColor(color); t.setPadding(0,dp(3),0,dp(3)); return t; }
    private TextView heading(String s) { TextView t=text(s,23,TEXT); t.setTypeface(null,Typeface.BOLD); return t; }
    private String appVersion() {
        try {
            android.content.pm.PackageInfo info=getPackageManager().getPackageInfo(getPackageName(),0);
            return "v"+info.versionName+" (빌드 "+info.versionCode+")";
        } catch(android.content.pm.PackageManager.NameNotFoundException e) { return "버전 확인 불가"; }
    }
    private LinearLayout card(LinearLayout parent) {
        LinearLayout v=column(); v.setPadding(dp(18),dp(15),dp(18),dp(15)); v.setBackground(shape(PANEL,18));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.setMargins(0,dp(6),0,dp(10)); parent.addView(v,lp); return v;
    }
    private Button button(LinearLayout parent,String label,Runnable action,boolean accent) {
        Button b=new Button(this); b.setText(label); b.setAllCaps(false); b.setTextSize(14); b.setTextColor(accent?BG:TEXT);
        b.setBackground(shape(accent?GREEN:Color.rgb(42,57,68),12));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(49)); lp.setMargins(0,dp(7),0,dp(7)); parent.addView(b,lp);
        b.setEnabled(!busy); b.setAlpha(busy?.5f:1f); b.setOnClickListener(v->action.run()); return b;
    }
    private EditText input(LinearLayout p,String hint,String value,boolean password) {
        EditText e=new EditText(this); e.setSingleLine(true); e.setTextSize(15); e.setTextColor(TEXT); e.setHintTextColor(MUTED); e.setHint(hint);
        e.setPadding(dp(12),dp(10),dp(12),dp(10)); e.setBackground(shape(BG,10));
        e.setInputType(InputType.TYPE_CLASS_TEXT|(password?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        e.setText(value); LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(50)); lp.setMargins(0,dp(7),0,dp(7)); p.addView(e,lp); return e;
    }
    private void render() {
        if(isFinishing() || isDestroyed()) return;
        quoteHandler.removeCallbacks(quoteTick);visibleQuoteChart=null;visibleQuoteLine=null;visibleQuoteCode="";
        ipView=null;ipCheckButton=null;ipCopyButton=null;
        root=column(); root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v,insets)-> { v.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom()); return insets; });
        setContentView(root);
        // 가로 화면은 세로 공간이 좁아 상단 정보를 한 줄로, 하단 메뉴를 얇게 줄인다.
        boolean wide=getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout header=column(); header.setPadding(dp(22),dp(wide?4:16),dp(22),dp(wide?2:8));
        String status=scope.equals("demo-v1")?"샘플 데이터 · 실제 계좌와 분리됨":scope.equals("unlinked")?"계좌 연결 전":mock?"모의투자 계좌":"실전 계좌 · 조회";
        if(wide) {
            TextView line=text("단타의 여왕   "+status,12,GREEN); line.setTypeface(null,Typeface.BOLD); line.setPadding(0,0,0,0); header.addView(line);
        } else {
            TextView logo=text("단타의 여왕",14,GREEN); logo.setTypeface(null,Typeface.BOLD); header.addView(logo);
            header.addView(text(appVersion(),12,MUTED)); header.addView(text(status,12,MUTED));
        }
        root.addView(header);
        ScrollView scroll=new ScrollView(this); scroll.setFillViewport(true); content=column(); content.setPadding(dp(22),dp(8),dp(22),dp(20)); scroll.addView(content); root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        if(busy) { ProgressBar progress=new ProgressBar(this); content.addView(progress,new LinearLayout.LayoutParams(-1,dp(36))); content.addView(text(busyTitle,14,GREEN)); if(!step.isEmpty()) content.addView(text(step,13,MUTED)); }
        if(!notice.isEmpty()) content.addView(text(notice,13,GREEN));
        try { switch(tab) { case 0: overview(); break; case 1: lots(); break; case 2: trades(); break; case 3: journal(); break; default: settings(); } }
        catch(Exception e) { content.addView(text("저장된 데이터를 읽지 못했습니다. 앱을 다시 실행해 주세요.",14,RED)); }
        nav=new LinearLayout(this); nav.setPadding(dp(9),dp(wide?2:8),dp(9),dp(wide?2:8)); nav.setBackgroundColor(PANEL);
        String[] labels={"요약","매매 짝","거래 내역","매매일지","계좌 설정"};
        for(int i=0;i<labels.length;i++) { final int next=i; TextView item=text(labels[i],12,i==tab?GREEN:MUTED); item.setGravity(Gravity.CENTER); item.setTypeface(null,Typeface.BOLD); item.setPadding(0,dp(wide?7:14),0,dp(wide?7:14)); nav.addView(item,new LinearLayout.LayoutParams(0,-2,1)); item.setOnClickListener(v->{notice="";openTab(next);}); }
        root.addView(nav); root.requestApplyInsets();
    }
    private void overview() throws Exception {
        content.addView(heading("나의 투자 기록")); content.addView(text("거래를 모으고, 판단을 돌아보세요.",14,MUTED));
        JSONObject meta=db.meta(scope);
        if(meta==null) {
            LinearLayout c=card(content); c.addView(text("첫 기록을 시작하세요",20,TEXT)); c.addView(text("계좌를 연결한 뒤 조회 기간을 선택하면 거래 내역과 손익이 이 기기에 저장됩니다.",14,MUTED));
            button(c,"키움 계좌 연결",()->openTab(4),true); button(c,"샘플로 둘러보기",this::demo,false); return;
        }
        List<JSONObject> profits=db.rows("profits",scope); BigDecimal total=BigDecimal.ZERO,fees=BigDecimal.ZERO,taxes=BigDecimal.ZERO;
        TreeMap<String,BigDecimal> months=new TreeMap<>(Collections.reverseOrder());
        for(JSONObject r:profits) { BigDecimal p=Numbers.parse(r.getString("tdy_sel_pl")); total=total.add(p); fees=fees.add(Numbers.parse(r.getString("tdy_trde_cmsn"))); taxes=taxes.add(Numbers.parse(r.getString("tdy_trde_tax"))); String m=r.getString("dt").substring(0,6); months.put(m,months.getOrDefault(m,BigDecimal.ZERO).add(p)); }
        LinearLayout c=card(content); c.addView(text("저장된 조회 기간의 실현 손익",13,MUTED)); TextView value=text(Numbers.format(total)+"원",32,total.signum()<0?RED:GREEN); value.setTypeface(null,Typeface.BOLD); c.addView(value);
        c.addView(text("키움 일별 실현 손익 합계 · 수수료·세금 재차감 없음",11,MUTED));
        c.addView(text("손익 조회 수수료  "+Numbers.format(fees)+"원    세금  "+Numbers.format(taxes)+"원",12,MUTED));
        c.addView(text("거래 "+db.rows("trades",scope).size()+"건  ·  일지 "+db.journal(scope).size()+"개",13,TEXT));
        try { Pairing.Result pr=db.pairing(scope); BigDecimal paired=BigDecimal.ZERO; long left=0;
            for(Pairing.Pair p:pr.pairs) paired=paired.add(p.profit()); for(Pairing.Lot l:pr.open) left+=l.remaining;
            TextView pairLine=text("매매 짝 손익 "+signed(paired)+"  ·  남은 물량 "+pr.open.size()+"묶음 "+Numbers.format(BigDecimal.valueOf(left))+"주",13,profitColor(paired));
            pairLine.setOnClickListener(v->{tab=1;render();}); c.addView(pairLine);
        } catch(Exception e) { c.addView(text("매매 짝을 계산하지 못했습니다.",12,RED)); }
        content.addView(text("월별 실현 손익",18,TEXT));
        if(months.isEmpty()) content.addView(text("조회된 기간에 실현 손익 기록이 없습니다.",13,MUTED));
        for(Map.Entry<String,BigDecimal> m:months.entrySet()) { LinearLayout row=card(content); row.addView(text(m.getKey().substring(0,4)+"년 "+m.getKey().substring(4)+"월",14,MUTED)); row.addView(text(Numbers.format(m.getValue())+"원",22,m.getValue().signum()<0?RED:GREEN)); }
        content.addView(text("종목별 실현 손익",18,TEXT));
        TreeMap<String,BigDecimal> symbols=new TreeMap<>(); Map<String,String> names=new HashMap<>();
        for(JSONObject r:db.rows("symbol_profits",scope)) {String code=r.getString("stk_cd");names.put(code,r.optString("stk_nm",code));symbols.put(code,symbols.getOrDefault(code,BigDecimal.ZERO).add(Numbers.parse(r.getString("tdy_sel_pl"))));}
        if(symbols.isEmpty())content.addView(text("조회된 종목별 실현 손익이 없습니다.",13,MUTED));
        for(Map.Entry<String,BigDecimal> s:symbols.entrySet()) {LinearLayout row=card(content);row.addView(text(names.get(s.getKey()),15,TEXT));row.addView(text(Numbers.format(s.getValue())+"원",22,s.getValue().signum()<0?RED:GREEN));}
        content.addView(text("보유 종목 · KRX 기준",18,TEXT));
        for(JSONObject r:db.rows("holdings",scope)) { LinearLayout h=card(content); h.addView(text(r.optString("stk_nm"),17,TEXT)); h.addView(text("보유 "+Numbers.format(Numbers.parse(r.optString("rmnd_qty")))+"주 · 평균 "+Numbers.money(r.optString("avg_prc")),13,MUTED)); h.addView(text("평가 손익  "+Numbers.money(r.optString("pl_amt")),18,Numbers.parse(r.optString("pl_amt")).signum()<0?RED:GREEN)); }
        StringBuilder saved=new StringBuilder(); for(String[] r:db.covered(scope)) saved.append(saved.length()==0?"":", ").append(Numbers.date(r[0])).append(" ~ ").append(Numbers.date(r[1]));
        content.addView(text("확정 저장 기간: "+(saved.length()==0?"없음":saved),12,MUTED));
        content.addView(text("저장 시각: "+java.time.Instant.ofEpochMilli(meta.getLong("synced")).atZone(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm")),12,MUTED));
        content.addView(text("월별 합계는 가져온 날짜만 포함합니다. 기간을 넓혀 동기화하면 기록이 추가됩니다. 보유 종목 평가는 실시간 시세가 아닙니다.",12,MUTED));
        button(content,"거래 내역 동기화",()->openTab(4),true);
    }
    private void trades() throws Exception {
        content.addView(heading("거래 내역")); content.addView(text("거래를 눌러 매매 이유와 복기를 남기세요.",13,MUTED));
        EditText search=input(content,"종목명 · 종목코드 검색","",false);
        Spinner filter=new Spinner(this); String[] options={"전체 거래","매수","매도"}; filter.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,options)); content.addView(filter);
        LinearLayout list=column(); content.addView(list); List<JSONObject> rows=db.rows("trades",scope);
        Runnable update=()-> { list.removeAllViews(); String query=search.getText().toString().trim().toLowerCase(Locale.ROOT); int count=0;
            for(JSONObject r:rows) { String side=Records.side(r); if(!query.isEmpty() && !(r.optString("stk_nm")+r.optString("stk_cd")).toLowerCase(Locale.ROOT).contains(query)) continue;
                if(filter.getSelectedItemPosition()>0 && !side.equals(options[filter.getSelectedItemPosition()])) continue;
                tradeCard(list,r); count++;
            }
            if(count==0) list.addView(text("표시할 거래가 없습니다. 계좌 설정에서 조회 기간을 선택해 동기화하세요.",14,MUTED));
        };
        search.addTextChangedListener(new TextWatcher() { public void beforeTextChanged(CharSequence s,int a,int c,int f) {} public void onTextChanged(CharSequence s,int a,int b,int c) { update.run(); } public void afterTextChanged(Editable e) {} });
        filter.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() { public void onItemSelected(AdapterView<?> p,View v,int pos,long id) {update.run();} public void onNothingSelected(AdapterView<?> p) {} }); update.run();
    }
    private void tradeCard(LinearLayout parent,JSONObject r) {
        try { String id=Records.tradeId(r),side=Records.side(r); LinearLayout c=card(parent);
            c.addView(text(side+"  ·  "+r.optString("stk_nm",r.optString("stk_cd")),18,side.equals("매도")?RED:GREEN));
            c.addView(text(Numbers.format(Numbers.parse(r.optString("trde_qty_jwa_cnt")))+"주 × "+Numbers.money(r.optString("trde_unit")),15,TEXT));
            String executed=r.optString("cntr_dt"),at=clock(Records.fillTime(r))+(Records.time(r.optString("cntr_tm")).isEmpty() && !Records.time(r.optString("ord_tm")).isEmpty()?"(주문)":"");
            if(Records.isPending(r)) {
                c.addView(text("체결일 "+Numbers.date(executed)+at+" · 결제 전",11,MUTED));
                c.addView(text("거래금액 "+Numbers.money(r.optString("trde_amt"))+" · 수수료·세금은 결제 후 반영",11,MUTED));
            } else {
                c.addView(text("거래일 "+Numbers.date(r.optString("trde_dt"))+(executed.isEmpty()?"":" · 체결일 "+Numbers.date(executed)+at),11,MUTED));
                c.addView(text("거래금액 "+Numbers.money(r.optString("trde_amt"))+" · 수수료 "+Numbers.money(r.optString("cmsn"))+" · 세금 "+Numbers.money(r.optString("trde_agri_tax")),11,MUTED));
            }
            String note=db.note(scope,id); c.addView(text(note.isEmpty()?"＋ 매매일지 작성":note,13,note.isEmpty()?MUTED:TEXT));
            c.setOnClickListener(v->editNote(id,r.optString("stk_nm")+" · "+Numbers.date(r.optString("cntr_dt",r.optString("trde_dt")))));
        } catch(Exception e) { parent.addView(text("읽을 수 없는 거래 기록",13,RED)); }
    }
    /** 주문 시각 HH:mm:ss → " HH:mm". 모르면 빈 값. */
    private static String clock(String time) { return time!=null && time.length()>=5?" "+time.substring(0,5):""; }
    private int profitColor(BigDecimal n) { return n.signum()<0?RED:GREEN; }
    private String signed(BigDecimal n) { return (n.signum()>0?"+":"")+Numbers.format(n)+"원"; }
    private void lots() throws Exception {
        content.addView(heading("매매 짝"));
        // 가져온 뒤에도 이 화면에 머문다. 샘플에서는 실제 계좌를 조회하지 않는다.
        if(!scope.equals("demo-v1")) button(content,"최신 거래 가져오기",()->sync(1),true);
        Pairing.Result r=db.pairing(scope);
        for(String issue:r.issues) content.addView(text(issue,12,RED));
        Map<String,String> names=new LinkedHashMap<>(); for(Pairing.Fill f:r.fills) names.putIfAbsent(f.code,f.name);
        Map<String,BigDecimal> held=new HashMap<>();
        for(JSONObject h:db.rows("holdings",scope)) { String code=Pairing.code(h.optString("stk_cd")); names.putIfAbsent(code,h.optString("stk_nm",code)); held.put(code,Numbers.parse(h.optString("rmnd_qty"))); }
        if(names.isEmpty()) { LinearLayout c=card(content); c.addView(text("짝지을 거래가 없습니다",18,TEXT)); c.addView(text("계좌 설정에서 거래 내역을 가져오세요.",14,MUTED)); button(c,"계좌 설정",()->openTab(4),true); return; }
        // 종목은 세 화면이 함께 쓴다. 체결이 있는 종목 중에서 고르고, 체결이 하나도 없을 때만 전체를 보여 준다.
        List<String> traded=new ArrayList<>(),holding=new ArrayList<>(); Set<String> openCodes=new HashSet<>(); for(Pairing.Lot l:r.open) openCodes.add(l.buy.code);
        for(String code:names.keySet()) if(!r.fillsOf(code).isEmpty()) { traded.add(code); BigDecimal q=held.get(code); if(openCodes.contains(code) || (q!=null && q.signum()>0)) holding.add(code); }
        // 기본은 물량이 남은 종목만 고르게 한다. 다 판 종목뿐이면 가릴 것이 없으므로 전부 보여 준다.
        final boolean canHide=!holding.isEmpty() && holding.size()<traded.size();
        final List<String> codes=canHide && !showSold?holding:traded;
        if(!codes.isEmpty() && !codes.contains(chartCode)) chartCode=codes.get(0);
        final String only=codes.isEmpty()?null:chartCode;
        LinearLayout pickCard=null; if(codes.size()>1 || canHide) { pickCard=card(content); pickCard.setOrientation(LinearLayout.HORIZONTAL); pickCard.setGravity(Gravity.CENTER_VERTICAL); pickCard.setPadding(dp(10),dp(4),dp(10),dp(4)); }
        if(codes.size()>1) {
            Spinner pick=new Spinner(this); List<String> labels=new ArrayList<>(); for(String code:codes) labels.add(names.get(code));
            // 닫힌 상태는 글자 높이만큼만 차지하고, 펼친 목록은 누르기 쉽게 넉넉한 줄 높이를 쓴다.
            ArrayAdapter<String> symbols=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,labels); symbols.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            pick.setAdapter(symbols); pick.setSelection(codes.indexOf(chartCode));
            pickCard.addView(pick,new LinearLayout.LayoutParams(0,-2,4));
            pick.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() { public void onItemSelected(AdapterView<?> p,View v,int pos,long id) { if(!codes.get(pos).equals(chartCode)) { chartCode=codes.get(pos); getPreferences(0).edit().putString("chartCode",chartCode).apply(); render(); } } public void onNothingSelected(AdapterView<?> p) {} });
        } else if(only!=null) { if(pickCard==null) content.addView(text(names.get(only),17,TEXT)); else pickCard.addView(text(names.get(only),17,TEXT),new LinearLayout.LayoutParams(0,-2,4)); }
        // 종목 목록 옆(4:1)에 둔다. 켜면 다 판 종목도 목록에 넣는다.
        if(canHide) { Button all=new Button(this); all.setText("전체"); all.setAllCaps(false); all.setTextSize(13); all.setPadding(0,0,0,0); all.setTextColor(showSold?BG:TEXT); all.setBackground(shape(showSold?GREEN:Color.rgb(42,57,68),10));
            all.setContentDescription(showSold?"다 판 종목 숨기기":"다 판 종목도 보기");
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(36),1); lp.setMargins(dp(6),0,0,0); pickCard.addView(all,lp);
            all.setOnClickListener(v->{ showSold=!showSold; getPreferences(0).edit().putBoolean("showSold",showSold).apply(); render(); }); }
        // 한 화면에 다 담으면 너무 길어 그래프·남은 물량·완료된 짝으로 나눈다.
        String[] views={"그래프","남은 물량","완료된 짝"}; LinearLayout pickView=new LinearLayout(this); content.addView(pickView);
        for(int i=0;i<views.length;i++) { final int next=i; Button b=new Button(this); b.setText(views[i]); b.setAllCaps(false); b.setTextSize(14); b.setTextColor(i==lotView?BG:TEXT); b.setBackground(shape(i==lotView?GREEN:Color.rgb(42,57,68),12));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(44),1); lp.setMargins(i==0?0:dp(5),dp(4),0,dp(8)); pickView.addView(b,lp);
            b.setOnClickListener(v->{ if(next!=lotView) { lotView=next; getPreferences(0).edit().putInt("lotView",next).apply(); render(); } }); }
        if(lotView==0) { if(only==null) content.addView(text("그래프로 볼 체결이 없습니다.",13,MUTED)); else chart(r); return; }
        if(lotView==2) { donePairs(r,only); return; }
        for(Map.Entry<String,String> s:names.entrySet()) {
            if(only!=null && !s.getKey().equals(only)) continue;
            List<Pairing.Lot> open=new ArrayList<>(); long remaining=0;
            for(Pairing.Lot l:r.open) if(l.buy.code.equals(s.getKey())) { open.add(l); remaining+=l.remaining; }
            long orphan=0; for(Map.Entry<String,Long> u:r.unmatched.entrySet()) if(r.fill(u.getKey()).code.equals(s.getKey())) orphan+=u.getValue();
            BigDecimal broker=held.get(s.getKey()); boolean mismatch=broker!=null && broker.compareTo(BigDecimal.valueOf(remaining))!=0;
            if(open.isEmpty() && orphan==0 && !mismatch) continue;
            open.sort((a,b)->b.buy.price.compareTo(a.buy.price));
            LinearLayout c=card(content); c.addView(text(s.getValue(),17,TEXT)); c.addView(text("남은 "+Numbers.format(BigDecimal.valueOf(remaining))+"주 · "+open.size()+"묶음",13,MUTED));
            for(Pairing.Lot l:open) {
                TextView line=text(Numbers.format(l.buy.price)+"원 × "+Numbers.format(BigDecimal.valueOf(l.remaining))+"주    "+(l.buy.opening?"기초 · ":"")+Numbers.date(l.buy.day),16,GREEN); c.addView(line);
                if(l.buy.opening) line.setOnLongClickListener(v->{ new AlertDialog.Builder(this).setTitle("기초 물량 삭제").setMessage(line.getText()).setNegativeButton("취소",null).setPositiveButton("삭제",(d,w)->{db.deleteOpeningLot(scope,l.buy.id);notice="기초 물량을 삭제했습니다.";render();}).show(); return true; });
            }
            if(mismatch) c.addView(text("키움 보유 "+Numbers.format(broker)+"주 · 장부 "+Numbers.format(BigDecimal.valueOf(remaining))+"주. 조회 기간 이전에 산 물량은 기초 물량으로 입력하세요.",12,RED));
            if(orphan>0) c.addView(text("매수 기록이 없는 매도 "+Numbers.format(BigDecimal.valueOf(orphan))+"주",12,RED));
        }
        button(content,"기초 물량 추가",()->addOpeningLot(names,r),false);
    }
    /** 완료된 짝 화면. only가 null이면 모든 종목. */
    private void donePairs(Pairing.Result r,String only) {
        content.addView(text("매도를 눌러 짝지을 매수를 직접 고를 수 있습니다. 손익은 수수료·세금 제외.",12,MUTED));
        Map<String,List<Pairing.Pair>> bySell=new LinkedHashMap<>(); BigDecimal total=BigDecimal.ZERO;
        for(int i=r.fills.size()-1;i>=0;i--) { Pairing.Fill f=r.fills.get(i); if(f.side.equals("매도") && (only==null || f.code.equals(only))) bySell.put(f.id,r.pairsOf(f.id)); }
        for(Map.Entry<String,List<Pairing.Pair>> e:bySell.entrySet()) {
            Pairing.Fill sell=r.fill(e.getKey()); LinearLayout c=card(content);
            c.addView(text(sell.name+" · "+Numbers.date(sell.day)+" 매도 "+Numbers.format(BigDecimal.valueOf(sell.qty))+"주",13,MUTED));
            for(Pairing.Pair p:e.getValue()) { BigDecimal profit=p.profit(); total=total.add(profit);
                c.addView(text(Numbers.format(p.buy.price)+" → "+Numbers.format(p.sell.price)+" × "+Numbers.format(BigDecimal.valueOf(p.qty))+"주   "+signed(profit)+(p.manual?"  · 직접 지정":""),15,profitColor(profit))); }
            Long orphan=r.unmatched.get(sell.id); if(orphan!=null) c.addView(text("짝 없음 "+Numbers.format(BigDecimal.valueOf(orphan))+"주",13,RED));
            c.setOnClickListener(v->editPairs(sell,r));
        }
        if(bySell.isEmpty()) content.addView(text("아직 매도 기록이 없습니다.",13,MUTED));
        else content.addView(text("짝 손익 합계  "+signed(total),16,profitColor(total)));
    }
    /** chartCode 종목의 그래프 화면. 종목은 lots()가 고른다. */
    private void chart(Pairing.Result r) {
        LinearLayout c=card(content);
        TextView quoteLine=text("",13,LotChart.QUOTE); c.addView(quoteLine);
        Switch hide=new Switch(this); hide.setText("완료된 짝 숨기기"); hide.setTextColor(TEXT); hide.setChecked(hideDone); c.addView(hide);
        LotChart chart=new LotChart(this); chart.setHideDone(hideDone); c.addView(chart,new LinearLayout.LayoutParams(-1,-2));
        showQuote(chart,quoteLine,chartCode);
        final String refreshCode=chartCode;
        button(c,"현재가 새로고침",()->showQuote(chart,quoteLine,refreshCode,true),false);
        LinearLayout steps=new LinearLayout(this); c.addView(steps);
        for(int d:new int[]{-1,1}) { Button b=new Button(this); b.setText(d<0?"◀ 이전 체결":"다음 체결 ▶"); b.setAllCaps(false); b.setTextColor(TEXT); b.setBackground(shape(Color.rgb(42,57,68),12));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(42),1); lp.setMargins(d<0?0:dp(5),dp(6),d<0?dp(5):0,0); steps.addView(b,lp); b.setOnClickListener(v->chart.moveCursor(chart.cursorIndex()+d)); }
        TextView at=text("",14,LotChart.CURSOR),now=text("",13,TEXT),held=text("",16,TEXT),detail=text("",12,MUTED); c.addView(at); c.addView(now); c.addView(held); c.addView(detail);
        final BigDecimal[] rates=costRates();
        // 그래프에서 고른 체결부터 이 종목의 짝과 손익을 계산한다. 그보다 앞선 체결은 그래프에서도 빠지므로 되돌리기 버튼을 둔다.
        final Pairing.Fill[] selected=new Pairing.Fill[1]; final String code=chartCode;
        String startId=db.pairStarts(scope).get(code); Pairing.Fill start=startId==null?null:r.fill(startId);
        if(start!=null) c.addView(text("짝 계산 시작: "+Numbers.date(start.day)+" "+start.side+" "+Numbers.format(start.price)+"원 × "+start.qty+"주 · 이전 체결은 제외",12,GREEN));
        LinearLayout startRow=new LinearLayout(this); c.addView(startRow);
        String[] startLabels=start==null?new String[]{"이 체결부터 짝 계산"}:new String[]{"이 체결부터 짝 계산","처음부터 계산"};
        for(int i=0;i<startLabels.length;i++) { final boolean reset=i==1; Button b=new Button(this); b.setText(startLabels[i]); b.setAllCaps(false); b.setTextColor(TEXT); b.setBackground(shape(Color.rgb(42,57,68),12));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(42),1); lp.setMargins(i==0?0:dp(5),dp(6),0,0); startRow.addView(b,lp);
            b.setOnClickListener(v->{
                if(reset) { db.setPairStart(scope,code,null); notice="처음 체결부터 다시 짝지었습니다."; render(); return; }
                Pairing.Fill f=selected[0]; if(f==null || f.opening) { toast("그래프에서 거래 체결을 먼저 골라 주세요."); return; }
                db.setPairStart(scope,code,f.id); notice=Numbers.date(f.day)+" "+f.side+" 체결부터 짝을 계산합니다."; render();
            }); }
        final String keep=cursorFill;
        chart.show(r,chartCode,f->{ selected[0]=f; cursorFill=f.id;
            BigDecimal quote=chart.quote(); now.setText(quote==null?"":versusNow(f,quote,rates)); now.setTextColor(quote==null?TEXT:profitColor(f.side.equals("매수")?quote.subtract(f.price):f.price.subtract(quote)));
            List<Pairing.Lot> lots=r.heldAt(f); long qty=0; StringBuilder ladder=new StringBuilder();
            for(Pairing.Lot l:lots) { qty+=l.remaining; if(ladder.length()>0) ladder.append('\n'); ladder.append(Numbers.format(l.buy.price)).append("원 × ").append(l.remaining).append("주"); }
            at.setText(String.format(Locale.KOREA,"%s%s %s %s원 × %d주 직후",Numbers.date(f.day),clock(f.time),f.side,Numbers.format(f.price),f.qty));
            held.setText(lots.isEmpty()?"남은 묶음 없음":"남은 "+lots.size()+"묶음 "+qty+"주\n"+ladder);
            StringBuilder partners=new StringBuilder();
            for(Pairing.Pair p:r.pairs) { Pairing.Fill other=p.buy==f?p.sell:p.sell==f?p.buy:null; if(other==null) continue;
                partners.append(partners.length()==0?"짝: ":", ").append(other.side).append(" ").append(Numbers.date(other.day)).append(" ").append(Numbers.format(other.price)).append("원 ").append(p.qty).append("주 (").append(signed(p.profit())).append(")"); }
            detail.setText(partners.length()==0?"이 체결은 아직 짝이 없습니다.":partners);
        });
        // 화면을 돌리거나 다시 그려도 고른 체결에 커서를 둔다.
        chart.moveCursorTo(keep);
        // 완료된 짝을 숨겨 그래프가 비면 아래 설명도 비운다.
        Runnable whenEmpty=()->{ if(chart.count()>0) return; selected[0]=null; at.setText("완료된 짝을 숨겨 그래프에 표시할 체결이 없습니다."); now.setText(""); held.setText(""); detail.setText(""); };
        whenEmpty.run();
        hide.setOnCheckedChangeListener((b,on)->{ hideDone=on; getPreferences(0).edit().putBoolean("hideDone",on).apply(); chart.setHideDone(on); whenEmpty.run(); });
    }
    /**
     * 수수료율·세금률. 저장된 결제 거래의 실제 수수료/거래금액, 매도 세금/매도금액으로 추정한다.
     * 기록이 없으면 온라인 수수료 0.015%, 매도 세금 0.20%를 쓴다. [0]=수수료율, [1]=세금률
     */
    private BigDecimal[] costRates() {
        BigDecimal amount=BigDecimal.ZERO,fee=BigDecimal.ZERO,sold=BigDecimal.ZERO,tax=BigDecimal.ZERO;
        try { for(JSONObject t:db.rows("trades",scope)) { if(Records.isPending(t)) continue;
                BigDecimal a=Numbers.parse(t.optString("trde_amt")).abs(); if(a.signum()==0) continue;
                amount=amount.add(a); fee=fee.add(Numbers.parse(t.optString("cmsn")).abs());
                if(Records.side(t).equals("매도")) { sold=sold.add(a); tax=tax.add(Numbers.parse(t.optString("trde_agri_tax")).abs()); } } }
        catch(Exception ignored) {}
        java.math.MathContext mc=java.math.MathContext.DECIMAL64;
        // [2]: 1이면 둘 다 내 기록에서 구한 값
        return new BigDecimal[]{ amount.signum()>0?fee.divide(amount,mc):new BigDecimal("0.00015"), sold.signum()>0?tax.divide(sold,mc):new BigDecimal("0.0020"), amount.signum()>0 && sold.signum()>0?BigDecimal.ONE:BigDecimal.ZERO };
    }
    /** 고른 체결과 현재가의 차이. 매수는 지금 팔면 남는 돈(매수·매도 수수료와 매도 세금 차감), 매도는 판 뒤 가격이 얼마나 움직였는지. */
    private String versusNow(Pairing.Fill f,BigDecimal quote,BigDecimal[] rates) {
        BigDecimal per=quote.subtract(f.price),qty=BigDecimal.valueOf(f.qty);
        String pct=f.price.signum()==0?"":String.format(Locale.KOREA," (%+.2f%%)",per.doubleValue()*100/f.price.doubleValue());
        String head="현재가 "+Numbers.format(quote)+"원 · 주당 "+(per.signum()>0?"+":"")+Numbers.format(per)+"원"+pct;
        if(!f.side.equals("매수")) {
            BigDecimal kept=f.price.subtract(quote).multiply(qty);
            return head+"\n판 뒤 변동: 지금 팔았다면 "+(kept.signum()>=0?"덜 받음 ":"더 받음 ")+Numbers.format(kept.abs().setScale(0,java.math.RoundingMode.HALF_UP))+"원";
        }
        BigDecimal buy=f.price.multiply(qty),sell=quote.multiply(qty);
        BigDecimal fees=buy.add(sell).multiply(rates[0]).setScale(0,java.math.RoundingMode.DOWN),tax=sell.multiply(rates[1]).setScale(0,java.math.RoundingMode.DOWN);
        BigDecimal net=sell.subtract(buy).subtract(fees).subtract(tax);
        return head+"\n지금 "+f.qty+"주 팔면 "+signed(net)+"  (수수료 "+Numbers.format(fees)+" · 세금 "+Numbers.format(tax)+")"
            +String.format(Locale.KOREA,"\n수수료율 %.3f%% · 세금률 %.2f%% (%s)",rates[0].doubleValue()*100,rates[1].doubleValue()*100,rates[2].signum()>0?"내 거래 기록 기준 추정":"기본값");
    }
    /** 화면이 보이는 동안 10초마다 조회한다. 마지막 저장 가격과 조회 실패는 구분해서 표시한다. */
    private void showQuote(LotChart chart,TextView line,String code) {
        showQuote(chart,line,code,false);
    }
    private void resetQuotes() {
        quoteGeneration++;quotes.clear();quoteAt.clear();quoteFrom.clear();quoteLoading.clear();quoteClient=newQuoteClient();quoteScope=scope;
        quoteHandler.removeCallbacks(quoteTick);
    }
    QuoteClient newQuoteClient() { return new QuoteClient(); }
    JSONObject loadQuoteCredentials() throws Exception { return secrets.load(); }
    private void scheduleQuote(long delay) {
        quoteHandler.removeCallbacks(quoteTick);
        if(quoteVisible && visibleQuoteChart!=null && !scope.equals("demo-v1"))quoteHandler.postDelayed(quoteTick,Math.max(1000,delay));
    }
    private void paintQuote(LotChart chart,TextView line,String code,String error) {
        String requestCode=quoteMarket.requestCode(code);
        BigDecimal cached=quotes.get(requestCode);Long when=quoteAt.get(requestCode);
        if(cached!=null && when!=null) {
            chart.setQuote(cached);
            line.setText(getString(R.string.quote_live,Numbers.format(cached),Instant.ofEpochMilli(when).atZone(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.ofPattern("HH:mm:ss")),quoteFrom.getOrDefault(requestCode,quoteMarket.label)+(mock?" · 모의":""),code));
        } else fallbackQuote(chart,line,code);
        if(!error.isEmpty()){line.append("\n");line.append(error);}
    }
    private void showQuote(LotChart chart,TextView line,String code,boolean force) {
        if(!quoteScope.equals(scope))resetQuotes();
        visibleQuoteChart=chart;visibleQuoteLine=line;visibleQuoteCode=code;
        paintQuote(chart,line,code,"");
        if(scope.equals("demo-v1")){line.setText("샘플 데이터 · 현재가 조회 없음");return;}
        final String requestCode=quoteMarket.requestCode(code);
        Long when=quoteAt.get(requestCode);
        if(!force && when!=null && System.currentTimeMillis()-when<QUOTE_INTERVAL){scheduleQuote(QUOTE_INTERVAL-(System.currentTimeMillis()-when));return;}
        if(quoteLoading.contains(requestCode))return;
        final JSONObject credentials;
        try {
            credentials=loadQuoteCredentials();
            if(credentials==null){paintQuote(chart,line,code,"계좌 설정에서 인증키를 저장해 주세요.");return;}
            if(!Records.scope(credentials.getString("key"),credentials.optBoolean("mock")).equals(scope)){
                paintQuote(chart,line,code,"선택한 계좌와 저장된 인증키가 다릅니다. 계좌 설정에서 연결을 확인해 주세요.");return;
            }
        } catch(Exception e){paintQuote(chart,line,code,"저장된 인증키를 읽지 못했습니다. 계좌 설정에서 다시 저장해 주세요.");return;}
        if(quotes.get(requestCode)==null)line.setText("현재가 불러오는 중…");
        quoteLoading.add(requestCode);quoteHandler.removeCallbacks(quoteTick);
        final long generation=quoteGeneration;final String selectedScope=scope;final QuoteClient client=quoteClient;
        quoteWorker.execute(()->{
            BigDecimal price=null;String error="",from=quoteMarket.label;
            try {price=client.price(credentials.getString("key"),credentials.getString("secret"),credentials.optBoolean("mock"),requestCode);}
            catch(KiwoomApi.ApiException e){
                // 통합 시세가 없는 종목은 KRX로 다시 묻는다. 인증·한도·통신 오류는 다시 물어도 같으므로 그대로 알린다.
                if(e.temporary || (e.code>=8000 && e.code<9000))error=reason(e);
                else try {price=client.price(credentials.getString("key"),credentials.getString("secret"),credentials.optBoolean("mock"),QuoteMarket.KRX.requestCode(code));from=QuoteMarket.KRX.label;}
                    catch(Exception x){error=reason(x);}
            }
            catch(Exception e){error=reason(e);}
            final BigDecimal result=price;final String failure=error,source=from;
            runOnUiThread(()->{
                if(isDestroyed() || isFinishing() || generation!=quoteGeneration || !scope.equals(selectedScope))return;
                quoteLoading.remove(requestCode);
                if(result!=null){quotes.put(requestCode,result);quoteAt.put(requestCode,System.currentTimeMillis());quoteFrom.put(requestCode,source);}
                if(visibleQuoteChart!=null && visibleQuoteCode.equals(code)){
                    paintQuote(visibleQuoteChart,visibleQuoteLine,code,failure);scheduleQuote(QUOTE_INTERVAL);
                }
            });
        });
    }
    private void fallbackQuote(LotChart chart,TextView line,String code) {
        chart.setQuote(null);
        try { for(JSONObject h:db.rows("holdings",scope)) if(Pairing.code(h.optString("stk_cd")).equals(code)) {
                BigDecimal p=Numbers.parse(h.optString("cur_prc")).abs(); if(p.signum()==0) break;
                JSONObject meta=db.meta(scope);String saved=meta==null?"확인 시각 없음":Instant.ofEpochMilli(meta.getLong("synced")).atZone(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.ofPattern("MM.dd HH:mm"));
                chart.setQuote(p); line.setText(getString(R.string.quote_saved,Numbers.format(p),code,saved)); return; } }
        catch(Exception ignored) {}
        line.setText("현재가 조회 전 · 저장된 가격 없음");
    }
    private LinearLayout dialogBody(AlertDialog.Builder b) {
        LinearLayout body=column(); body.setPadding(dp(22),dp(8),dp(22),dp(8)); ScrollView sv=new ScrollView(this); sv.addView(body); b.setView(sv); return body;
    }
    private EditText numberInput(LinearLayout p,String hint,String value) { EditText e=input(p,hint,value,false); e.setInputType(InputType.TYPE_CLASS_NUMBER); return e; }
    private void editPairs(Pairing.Fill sell,Pairing.Result r) {
        AlertDialog.Builder b=new AlertDialog.Builder(this).setTitle(sell.name+" "+Numbers.format(sell.price)+"원 × "+Numbers.format(BigDecimal.valueOf(sell.qty))+"주 매도");
        LinearLayout body=dialogBody(b); body.addView(text("각 매수 묶음에서 몇 주를 이 매도로 팔았는지 입력하세요. 비워 둔 수량은 자동(LIFO)으로 짝짓습니다.",13,MUTED));
        Map<String,EditText> fields=new LinkedHashMap<>(); Map<String,Long> limits=new HashMap<>();
        for(int i=r.fills.size()-1;i>=0;i--) { Pairing.Fill buy=r.fills.get(i);
            if(!buy.side.equals("매수") || !buy.code.equals(sell.code) || !buy.before(sell)) continue;
            long mine=0,others=0; for(Pairing.Pair p:r.pairs) if(p.buy==buy) { if(p.sell==sell) mine+=p.qty; else if(p.manual) others+=p.qty; }
            long limit=buy.qty-others; if(limit<=0) continue; limits.put(buy.id,limit);
            body.addView(text(Numbers.format(buy.price)+"원 · "+Numbers.date(buy.day)+(buy.opening?" 기초":"")+" · 최대 "+limit+"주",14,TEXT));
            fields.put(buy.id,numberInput(body,"0",mine>0?String.valueOf(mine):""));
        }
        if(fields.isEmpty()) body.addView(text("이 매도보다 먼저 산 매수 묶음이 없습니다. 기초 물량을 먼저 추가하세요.",13,RED));
        b.setNegativeButton("닫기",null).setNeutralButton("자동으로",(d,w)->{db.setPairs(scope,sell.id,Collections.emptyMap());notice="자동 짝(LIFO)으로 되돌렸습니다.";render();});
        b.setPositiveButton("저장",(d,w)->{
            Map<String,Long> chosen=new LinkedHashMap<>(); long sum=0;
            for(Map.Entry<String,EditText> e:fields.entrySet()) { String v=e.getValue().getText().toString().trim(); if(v.isEmpty()) continue;
                long q; try {q=Long.parseLong(v);} catch(NumberFormatException ex) {toast("수량을 숫자로 입력해 주세요.");return;}
                if(q<0 || q>limits.get(e.getKey())) {toast("묶음별 최대 수량을 넘었습니다.");return;}
                if(q>0) {chosen.put(e.getKey(),q);sum+=q;} }
            if(sum>sell.qty) {toast("매도 수량("+sell.qty+"주)보다 많습니다.");return;}
            db.setPairs(scope,sell.id,chosen); notice="짝을 저장했습니다."; render();
        });
        b.show();
    }
    private void addOpeningLot(Map<String,String> names,Pairing.Result r) {
        AlertDialog.Builder b=new AlertDialog.Builder(this).setTitle("기초 물량 추가");
        LinearLayout body=dialogBody(b); body.addView(text("조회 기간 이전에 산 물량을 매수 묶음으로 등록합니다.",13,MUTED));
        List<String> codes=new ArrayList<>(names.keySet()); List<String> labels=new ArrayList<>(); for(String c:codes) labels.add(names.get(c)+" ("+c+")");
        Spinner symbol=new Spinner(this); symbol.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,labels)); body.addView(symbol);
        String first=r.fills.isEmpty()?LocalDate.now(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.BASIC_ISO_DATE):LocalDate.parse(r.fills.get(0).day,DateTimeFormatter.BASIC_ISO_DATE).minusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE);
        EditText day=numberInput(body,"매수일 (예: 20260901)",first),price=numberInput(body,"매수 단가 (원)",""),qty=numberInput(body,"수량 (주)","");
        b.setNegativeButton("취소",null).setPositiveButton("추가",(d,w)->{
            try { String code=codes.get(symbol.getSelectedItemPosition());
                db.addOpeningLot(scope,code,names.get(code),day.getText().toString().trim(),price.getText().toString().trim(),Long.parseLong(qty.getText().toString().trim()));
                notice="기초 물량을 추가했습니다."; render();
            } catch(IllegalArgumentException e) {toast(e instanceof NumberFormatException?"가격과 수량을 확인해 주세요.":e.getMessage());}
            catch(Exception e) {toast("날짜·가격·수량을 확인해 주세요.");}
        });
        b.show();
    }
    private void journal() throws Exception {
        content.addView(heading("매매일지")); content.addView(text("매매 이유, 지킨 원칙, 다음에 바꿀 점.",14,MUTED));
        List<JSONObject> entries=db.journal(scope);
        if(entries.isEmpty()) { LinearLayout c=card(content); c.addView(text("아직 작성한 일지가 없습니다",18,TEXT)); c.addView(text("거래 내역에서 거래를 선택해 첫 일지를 남겨보세요.",14,MUTED)); button(c,"거래 내역 보기",()->{tab=2;render();},true); }
        for(JSONObject entry:entries) {
            JSONObject r=entry.optJSONObject("trade"); LinearLayout c=card(content); String title=r==null?"거래 "+entry.getString("id"):r.optString("stk_nm")+" · "+Numbers.date(r.optString("trde_dt"));
            c.addView(text(title,17,GREEN)); c.addView(text(entry.getString("note"),15,TEXT));
            c.setOnClickListener(v->editNote(entry.optString("id"),title));
        }
        button(content,"기록 백업 파일 저장",this::export,false);
    }
    private void editNote(String id,String title) {
        EditText e=new EditText(this); e.setText(db.note(scope,id)); e.setTextColor(TEXT); e.setHintTextColor(MUTED); e.setHint("매매 이유\n당시 판단\n잘한 점과 개선할 점"); e.setMinLines(6); e.setGravity(Gravity.TOP); e.setPadding(dp(20),dp(16),dp(20),dp(16)); e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        final String noteScope=scope;
        new AlertDialog.Builder(this).setTitle(title).setView(e).setNegativeButton("닫기",null).setPositiveButton("저장",(d,w)->{ db.note(noteScope,id,e.getText().toString()); notice="일지를 저장했습니다."; render(); }).show();
    }
    private void settings() throws Exception {
        content.addView(heading("계좌 연결")); content.addView(text("앱 버전  "+appVersion(),13,MUTED)); content.addView(text("인증키는 이 기기에 암호화해 보관합니다.",13,MUTED));
        LinearLayout ipCard=card(content);ipCard.addView(text("현재 접속 IP · 공인 IPv4",17,GREEN));
        ipView=text(ipStatus,15,TEXT);ipView.setTextIsSelectable(true);ipCard.addView(ipView);
        ipCheckButton=button(ipCard,"IP 확인 / 새로고침",this::lookupIp,false);
        ipCopyButton=button(ipCard,"IP 주소 복사",()->{
            if(publicIp.isEmpty())return;
            android.content.ClipboardManager clipboard=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(ClipData.newPlainText("공인 IPv4",publicIp));toast("IP 주소를 복사했습니다.");
        },false);
        ipCard.addView(text("휴대폰의 현재 연결망에서 확인합니다. Wi-Fi·LTE/5G·VPN을 바꾼 뒤에는 다시 조회하세요. ipify로 확인한 IPv4이며 키움에 등록된 IP와 비교하세요.",12,MUTED));paintIp();
        LinearLayout c=card(content); JSONObject saved=null; try {saved=secrets.load();} catch(Exception e) {c.addView(text("저장된 키를 읽지 못했습니다. 다시 입력해 주세요.",13,RED));}
        final boolean hasSaved=saved!=null;
        c.addView(text(hasSaved?"인증키 저장됨 · 수정할 때만 입력":"키움 REST API 인증키",15,GREEN));
        EditText key=input(c,"App Key","",true),secret=input(c,"Secret Key","",true);
        Switch environment=new Switch(this); environment.setText("모의투자 계좌"); environment.setTextColor(TEXT); environment.setChecked(saved!=null&&saved.optBoolean("mock")); c.addView(environment);
        button(c,"인증키 저장",()->{
            try { String k=key.getText().toString().trim(),s=secret.getText().toString().trim();
                if(k.isEmpty() || s.isEmpty()) { toast("App Key와 Secret Key를 모두 입력해 주세요."); return; }
                String newScope=Records.scope(k,environment.isChecked()); secrets.save(k,s,environment.isChecked()); scope=newScope;mock=environment.isChecked(); resetQuotes();persist(); key.setText("");secret.setText(""); notice="인증키를 저장했습니다. 아래에서 동기화하세요."; render();
            } catch(Exception e) {toast("인증정보를 저장하지 못했습니다.");}
        },true);
        c.addView(text("키움에 등록된 공인 IP에서 조회해야 합니다. Wi-Fi나 모바일망이 바뀌면 등록 IP를 확인해 주세요. 실전·모의 키는 각각 다릅니다.",12,MUTED));
        c.addView(text("다른 키로 변경하면 기록을 분리합니다. 키를 재발급했다면 이전 기록은 백업해 두세요.",12,MUTED));
        button(c,"연결 확인 · 인증만 테스트",this::testConnection,false);
        LinearLayout sync=card(content); sync.addView(text("거래 내역 동기화",18,TEXT));
        sync.addView(text("조회 기간 · 오늘까지 · 바꾸면 바로 가져옵니다",13,MUTED));
        Spinner range=new Spinner(this); range.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,PERIOD_LABELS)); range.setEnabled(!busy);
        range.setSelection(Math.max(0,Arrays.asList(PERIODS).indexOf(period))); sync.addView(range,new LinearLayout.LayoutParams(-1,dp(48)));
        sync.addView(text(Numbers.date(from)+" ~ "+Numbers.date(to),15,TEXT));
        range.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p,View v,int pos,long id) { if(!PERIODS[pos].equals(period)) { period=PERIODS[pos]; applyPeriod(); persist(); render(); sync(); } }
            public void onNothingSelected(AdapterView<?> p) {} });
        sync.addView(text("거래일 기준 조회 · 국내주식 KRX/NXT 거래 포함\n결제(체결 2영업일 후) 전 최근 체결도 함께 가져옵니다.\n이미 저장한 기간은 건너뛰고, 1년이 넘으면 나눠서 가져옵니다.\n보유 종목 평가는 KRX 기준입니다.",12,MUTED));
        button(sync,"새로고침 · 최신 체결 가져오기",this::sync,true);
        button(content,"샘플 데이터로 둘러보기",this::demo,false);
        if(hasSaved && scope.equals("demo-v1")) button(content,"내 계좌 기록으로 돌아가기",()->{ try {JSONObject credentials=secrets.load();scope=Records.scope(credentials.getString("key"),credentials.getBoolean("mock"));mock=credentials.getBoolean("mock");persist();tab=0;render();} catch(Exception e){toast("저장된 키를 읽지 못했습니다.");}},false);
        button(content,"기록 백업 파일 저장",this::export,false);
        button(content,"백업 파일에서 복원",this::pickBackup,false);
        button(content,"현재 계좌의 저장 기록 삭제",()->new AlertDialog.Builder(this).setTitle("저장 기록 삭제").setMessage("현재 선택한 계좌의 거래·손익·일지를 이 기기에서 삭제합니다. 먼저 백업 파일을 저장해 주세요.").setNegativeButton("취소",null).setPositiveButton("삭제",(d,w)->{db.clearScope(scope);notice="저장 기록을 삭제했습니다.";render();}).show(),false);
        if(hasSaved) button(content,"인증키 삭제",()->new AlertDialog.Builder(this).setTitle("연결 해제").setMessage("저장된 인증키를 삭제합니다. 거래 기록과 일지는 기기에 남습니다.").setNegativeButton("취소",null).setPositiveButton("삭제",(d,w)->{notice=secrets.clear()?"인증키를 삭제했습니다.":"인증키 삭제를 완료하지 못했습니다.";resetQuotes();render();}).show(),false);
    }
    private android.net.Network currentNetwork() {
        android.net.ConnectivityManager manager=(android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
        return manager==null?null:manager.getActiveNetwork();
    }
    private String networkLabel(android.net.Network network) {
        android.net.ConnectivityManager manager=(android.net.ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
        android.net.NetworkCapabilities c=manager==null||network==null?null:manager.getNetworkCapabilities(network);
        if(c==null)return "네트워크";
        if(c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN))return "VPN";
        if(c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI))return "Wi-Fi";
        if(c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR))return "모바일 데이터 (LTE/5G)";
        return "네트워크";
    }
    private void paintIp() {
        if(ipView!=null)ipView.setText(ipStatus);
        if(ipCheckButton!=null)ipCheckButton.setEnabled(!busy && !ipLoading);
        if(ipCopyButton!=null)ipCopyButton.setEnabled(!busy && !ipLoading && !publicIp.isEmpty());
    }
    private void lookupIp() {
        if(ipLoading || isDestroyed())return;
        final android.net.Network network=currentNetwork();final String connection=networkLabel(network);
        ipLoading=true;publicIp="";ipStatus="공인 IP 확인 중…";paintIp();
        ipWorker.execute(()->{
            String address="";
            try{address=new PublicIpClient().fetch();}catch(Exception ignored){}
            final String result=address;
            runOnUiThread(()->{
                if(isDestroyed() || isFinishing())return;
                ipLoading=false;
                if(!java.util.Objects.equals(network,currentNetwork()))ipStatus="조회 중 연결망이 바뀌었습니다. 다시 조회해 주세요.";
                else if(result.isEmpty())ipStatus="공인 IP를 확인하지 못했습니다. 인터넷 연결을 확인하고 다시 시도해 주세요.";
                else {publicIp=result;ipStatus=result+"\n"+connection+" · "+LocalTime.now(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.ofPattern("HH:mm:ss"))+" 확인";}
                paintIp();
            });
        });
    }
    /** 조회 기간은 항상 오늘까지. 일 단위는 오늘 포함 N일, 연 단위는 N년 전 다음 날부터. */
    static String[] periodRange(String period,LocalDate today) {
        int n=Integer.parseInt(period.substring(0,period.length()-1));
        LocalDate start=period.endsWith("y")?today.minusYears(n).plusDays(1):today.minusDays(n-1);
        return new String[]{start.format(DateTimeFormatter.BASIC_ISO_DATE),today.format(DateTimeFormatter.BASIC_ISO_DATE)};
    }
    private void applyPeriod() { String[] r=periodRange(period,LocalDate.now(ZoneId.of("Asia/Seoul"))); from=r[0]; to=r[1]; }
    private void persist() { getPreferences(0).edit().putString("scope",scope).putBoolean("mock",mock).putString("period",period).apply(); }
    private void testConnection() {
        if(busy)return;
        final JSONObject credentials;
        try {credentials=secrets.load();if(credentials==null){toast("먼저 인증키를 저장해 주세요.");return;}}
        catch(Exception e){toast("저장된 인증키를 읽지 못했습니다. 다시 저장해 주세요.");return;}
        busy=true;notice="인증 연결을 확인하는 중입니다.";render();activeApi=new KiwoomApi(credentials.optBoolean("mock"));
        worker.execute(()->{
            String message;
            try {activeApi.authenticate(credentials.getString("key"),credentials.getString("secret"));message="인증 성공 · 현재 네트워크에서 키움 토큰 발급이 가능합니다. 이제 기간을 선택해 거래 내역을 조회하세요.";}
            catch(KiwoomApi.ApiException e){message=e.getMessage();}
            catch(Exception e){message="인증 확인을 완료하지 못했습니다. 다시 시도해 주세요.";}
            final String result=message;runOnUiThread(()->{if(isDestroyed()||isFinishing())return;busy=false;activeApi=null;notice=result;render();});
        });
    }
    private void sync() { sync(0); }
    /** doneTab: 가져오기에 성공한 뒤 보여 줄 탭. */
    private void sync(int doneTab) {
        if(busy) return;
        applyPeriod();
        final JSONObject credentials; final String targetScope; final List<String[]> chunks;
        try { credentials=secrets.load(); if(credentials==null) {toast("먼저 인증키를 저장해 주세요.");return;} targetScope=Records.scope(credentials.getString("key"),credentials.getBoolean("mock")); }
        catch(Exception e) {toast("저장된 키를 읽지 못했습니다. 다시 입력해 주세요.");return;}
        // 이미 확정 저장한 기간은 건너뛰고, 빠진 기간만 1년 이하 구간으로 나눠 받는다.
        try { chunks=Records.chunks(db.missing(targetScope,from,to)); } catch(Exception e) {toast("저장된 기록을 읽지 못했습니다.");return;}
        try { if(chunks.isEmpty() && db.tradesWithoutTime(targetScope).isEmpty()) { notice="선택한 기간은 이미 모두 저장되어 있습니다."; render(); return; } }
        catch(Exception e) {toast("저장된 기록을 읽지 못했습니다.");return;}
        final String settledThrough=LocalDate.now(ZoneId.of("Asia/Seoul")).minusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE);
        busy=true; notice=""; step=""; render();
        activeApi=new KiwoomApi(credentials.optBoolean("mock"));
        worker.execute(()->{
            String result; int done=0,trades=0,pending=0; String pendingNotice=""; StringBuilder failures=new StringBuilder();
            try { String token=activeApi.authenticate(credentials.getString("key"),credentials.getString("secret"));
                for(int i=0;i<chunks.size();i++) { String[] c=chunks.get(i);
                    final String label=(chunks.size()>1?(i+1)+"/"+chunks.size()+" 구간 · ":"")+Numbers.date(c[0])+" ~ "+Numbers.date(c[1]);
                    runOnUiThread(()->{ if(busy) {step=label;render();} });
                    // 한 구간이 실패해도 나머지 구간은 계속 받는다. 실패한 구간은 확정 저장 기간에 넣지 않아 다음에 다시 시도한다.
                    try {
                        KiwoomApi.Snapshot snapshot=activeApi.fetch(token,c[0],c[1]); db.snapshot(targetScope,c[0],c[1],snapshot,settledThrough);
                        done++; trades+=snapshot.trades.length(); pending+=snapshot.pending; if(!snapshot.pendingNotice.isEmpty()) pendingNotice=snapshot.pendingNotice;
                    } catch(InterruptedException e) { throw e;
                    } catch(Exception e) {
                        String why=reason(e); failures.append("\n· ").append(Numbers.date(c[0])).append(" ~ ").append(Numbers.date(c[1])).append(": ").append(why);
                        android.util.Log.w("StockDiary","sync "+c[0]+"~"+c[1]+" failed: "+why+" "+where(e));
                    }
                }
                result=chunks.isEmpty()?"선택한 기간은 이미 모두 저장되어 있습니다.":(done==chunks.size()?"동기화 완료 · ":chunks.size()+"개 구간 중 "+done+"개 저장 · ")+"새로 받은 거래 "+trades+"건"+(pending>0?" (결제 전 체결 "+pending+"건 포함)":"")+(pendingNotice.isEmpty()?"":"\n"+pendingNotice);
                if(failures.length()>0) result+="\n못 받은 구간 (다시 동기화하면 다시 시도):"+failures;
                // 결제된 거래에는 체결 시각이 없어 그날 주문체결내역의 주문 시각을 붙인다. 날짜마다 한 번만 확인한다.
                Map<String,List<JSONObject>> untimed=db.tradesWithoutTime(targetScope); int day=0,timeFailures=0;
                for(Map.Entry<String,List<JSONObject>> e:untimed.entrySet()) {
                    final String label="체결 시각 확인 "+(++day)+"/"+untimed.size()+" · "+Numbers.date(e.getKey());
                    runOnUiThread(()->{ if(busy) {step=label;render();} });
                    try { Records.attachTimes(e.getValue(),activeApi.orderFills(token,e.getKey())); db.updateTrades(targetScope,e.getValue()); done=Math.max(done,1); }
                    catch(InterruptedException x) { throw x; }
                    catch(Exception x) { timeFailures++; android.util.Log.w("StockDiary","time "+e.getKey()+" failed: "+reason(x)+" "+where(x)); }
                }
                if(timeFailures>0) result+="\n체결 시각을 확인하지 못한 날 "+timeFailures+"일 (다음 동기화 때 다시 시도)";
            }
            catch(KiwoomApi.ApiException e) {result=e.getMessage();}
            catch(Exception e) {result="동기화하지 못했습니다. 인터넷·인증키·등록 IP를 확인해 주세요. 기존 기록은 유지됩니다.";}
            final String message=result; final boolean ok=done>0;
            runOnUiThread(()->{ if(isDestroyed() || isFinishing()) return;busy=false;step="";activeApi=null;if(ok){scope=targetScope;mock=credentials.optBoolean("mock");persist();tab=doneTab;}notice=message;render(); });
        });
    }
    /** 화면과 로그에 남겨도 되는 실패 사유. 서버 원문이나 응답 값은 넣지 않는다. */
    private static String reason(Exception e) {
        if(e instanceof KiwoomApi.ApiException) return e.getMessage();
        if(e instanceof NumberFormatException) return "응답의 숫자 형식을 읽지 못했습니다.";
        if(e instanceof IllegalArgumentException) return e.getMessage();
        if(e instanceof JSONException) return "응답 형식이 예상과 다릅니다.";
        return "통신 또는 저장 오류 ("+e.getClass().getSimpleName()+")";
    }
    /** 실패 위치(앱 코드의 호출 줄)만 남긴다. */
    private static String where(Exception e) {
        StringBuilder out=new StringBuilder(e.getClass().getSimpleName());
        for(StackTraceElement f:e.getStackTrace()) if(f.getClassName().startsWith("kr.stockdiary")) out.append(" < ").append(f.getClassName().substring(14)).append(':').append(f.getLineNumber());
        return out.toString();
    }
    private void demo() {
        if(busy)return;
        try(InputStream in=getAssets().open("demo.json")) {
            ByteArrayOutputStream bytes=new ByteArrayOutputStream(); byte[] buffer=new byte[4096]; int read;
            while((read=in.read(buffer))!=-1) bytes.write(buffer,0,read);
            JSONObject data=new JSONObject(bytes.toString("UTF-8"));
            scope="demo-v1";mock=false;
            db.snapshot(scope,"20261001","20261009",new KiwoomApi.Snapshot(data.getJSONArray("trades"),data.getJSONArray("profits"),data.getJSONArray("holdings"),data.getJSONObject("balance"),data.getJSONArray("symbolProfits")));
            if(db.note(scope,"20261006:000000002").isEmpty()) db.note(scope,"20261006:000000002","매도 이유: 계획한 목표가에 도달해 일부 정리.\n복기: 충동적으로 전량 매도하지 않고 계획을 지켰다.");
            persist(); tab=0;notice="샘플 데이터입니다. 실제 계좌 거래가 아닙니다.";render();
        } catch(Exception e) {toast("샘플을 불러오지 못했습니다.");}
    }
    private void export() {
        try { exportData=db.backup(scope).toString(2);Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE,"stock-diary-"+LocalDate.now()+".json");startActivityForResult(i,101);
        } catch(Exception e) {toast("백업 파일을 준비하지 못했습니다.");}
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request==101 && result==RESULT_OK && data!=null && data.getData()!=null && exportData!=null) {
            try(OutputStream out=getContentResolver().openOutputStream(data.getData())) { if(out==null)throw new IOException();out.write(exportData.getBytes(java.nio.charset.StandardCharsets.UTF_8));toast("백업 파일을 저장했습니다."); }
            catch(Exception e){toast("백업 파일을 저장하지 못했습니다.");}
        }
        exportData=null;
        if(request==102 && result==RESULT_OK && data!=null && data.getData()!=null) readBackup(data.getData());
    }
    /** 복원은 연결한 계좌의 저장 공간에만 한다. 샘플이나 연결 전 상태에 넣으면 키를 저장할 때 기록이 따라오지 않는다. */
    private void pickBackup() {
        if(busy) return;
        if(scope.equals("unlinked") || scope.equals("demo-v1")) { toast("먼저 인증키를 저장해 계좌를 연결해 주세요."); return; }
        try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),102); }
        catch(ActivityNotFoundException e) { toast("파일을 고를 앱을 찾지 못했습니다."); }
    }
    private void readBackup(android.net.Uri uri) {
        if(busy) return;
        final String target=scope; busy=true; busyTitle="백업 파일을 읽는 중…"; notice=""; render();
        worker.execute(()->{
            JSONObject parsed=null; String error="";
            try(InputStream in=getContentResolver().openInputStream(uri)) {
                if(in==null) throw new IOException();
                ByteArrayOutputStream bytes=new ByteArrayOutputStream(); byte[] buffer=new byte[8192]; int read;
                while((read=in.read(buffer))!=-1) { bytes.write(buffer,0,read); if(bytes.size()>64_000_000) throw new IllegalArgumentException("백업 파일이 너무 큽니다."); }
                parsed=new JSONObject(bytes.toString("UTF-8")); DiaryDb.checkBackup(parsed);
            } catch(IllegalArgumentException e) { error=e.getMessage();
            } catch(Exception e) { error="백업 파일을 읽지 못했습니다. 이 앱에서 저장한 JSON 파일인지 확인해 주세요."; }
            final JSONObject backup=parsed; final String failure=error;
            runOnUiThread(()->{ if(isDestroyed() || isFinishing()) return; busy=false; busyTitle=SYNCING; notice=failure; render(); if(failure.isEmpty()) confirmRestore(target,backup); });
        });
    }
    private static int count(JSONObject backup,String key) { JSONArray a=backup.optJSONArray(key); return a==null?0:a.length(); }
    private void confirmRestore(String target,JSONObject backup) {
        String saved=""; try { saved="\n백업 저장 시각 "+Instant.parse(backup.optString("exported")).atZone(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm")); } catch(Exception ignored) {}
        new AlertDialog.Builder(this).setTitle("백업에서 복원")
            .setMessage("거래 "+count(backup,"trades")+"건 · 일지 "+count(backup,"journal")+"개 · 기초 물량 "+count(backup,"openingLots")+"개"+saved+"\n\n현재 계좌에 저장된 거래·손익·일지·매매 짝을 모두 지우고 이 백업 내용으로 바꿉니다. 되돌릴 수 없습니다.")
            .setNegativeButton("취소",null).setPositiveButton("복원",(d,w)->restoreBackup(target,backup)).show();
    }
    private void restoreBackup(String target,JSONObject backup) {
        if(busy || !scope.equals(target)) return;
        busy=true; busyTitle="백업을 복원하는 중…"; notice=""; render();
        worker.execute(()->{
            String message; boolean done=false;
            try { db.restore(target,backup); done=true; message="백업을 복원했습니다 · 거래 "+count(backup,"trades")+"건 · 일지 "+count(backup,"journal")+"개"; }
            catch(IllegalArgumentException e) { message=e.getMessage(); }
            catch(Exception e) { message="복원하지 못했습니다. 기존 기록은 유지됩니다."; }
            final String result=message; final boolean ok=done;
            runOnUiThread(()->{ if(isDestroyed() || isFinishing()) return; busy=false; busyTitle=SYNCING; if(ok) tab=0; notice=result; render(); });
        });
    }
    private void toast(String s) {Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
}
