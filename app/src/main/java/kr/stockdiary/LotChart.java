package kr.stockdiary;

import android.content.Context;
import android.graphics.*;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.OverScroller;
import java.math.BigDecimal;
import java.util.*;

/**
 * 종목 하나의 매수(▲)·매도(▼)를 체결 순서대로 놓고 짝을 선으로 잇는다.
 * 표시가 서로 겹치지 않을 만큼 간격을 두고, 화면보다 길어지면 좌우로 끌어 넘긴다. 눌러서 기준 시점을 고른다.
 */
final class LotChart extends View {
    interface OnCursor { void moved(Pairing.Fill at); }
    static final int BUY=Color.rgb(122,226,182), SELL=Color.rgb(255,145,145), TEXT=Color.rgb(238,244,248), MUTED=Color.rgb(161,176,189), GRID=Color.rgb(42,57,68), CURSOR=Color.rgb(255,214,102), QUOTE=Color.rgb(125,190,255);
    /** 현재가. 없으면 null. */
    private BigDecimal quote;

    private final float density;
    private final Paint line=new Paint(Paint.ANTI_ALIAS_FLAG), fill=new Paint(Paint.ANTI_ALIAS_FLAG), label=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path=new Path();
    private Pairing.Result result; private List<Pairing.Fill> fills=Collections.emptyList(); private final List<Pairing.Pair> pairs=new ArrayList<>();
    private final Map<Pairing.Fill,Integer> index=new IdentityHashMap<>();
    private final DashPathEffect dash;
    private double low,high; private int cursor=-1; private OnCursor listener;
    /** 체결별 가로 위치(그래프 왼쪽 끝 기준, 넘기기 전)와 전체 길이, 지금 넘긴 거리. */
    private float[] xs=new float[0]; private float contentWidth,scroll;
    private final OverScroller scroller; private VelocityTracker velocity;

    LotChart(Context c) { super(c); density=c.getResources().getDisplayMetrics().density; label.setTextSize(11*density); dash=new DashPathEffect(new float[]{dp(5),dp(4)},0); scroller=new OverScroller(c); }
    private float dp(float n) { return n*density; }

    private String code=""; private boolean hideDone;
    void show(Pairing.Result r,String code,OnCursor l) { result=r; listener=l; this.code=code; rebuild(null); }
    /** 이미 판 것은 모두 그래프에서 빼고 아직 들고 있는 매수 묶음만 남긴다. 일부만 판 묶음의 매도와 짝 없는 매도도 뺀다. */
    void setHideDone(boolean hide) {
        if(hide==hideDone) return;
        hideDone=hide; if(result!=null) rebuild(cursor>=0 && cursor<fills.size()?fills.get(cursor).id:null);
    }
    /** 그래프에 보이는 체결 수. */
    int count() { return fills.size(); }
    void moveCursorTo(String id) { for(int i=0;i<fills.size();i++) if(fills.get(i).id.equals(id)) { moveCursor(i); return; } }
    /** keepId 체결이 여전히 보이면 기준 시점을 거기 두고, 아니면 마지막 체결에 둔다. */
    private void rebuild(String keepId) {
        List<Pairing.Fill> all=result.fillsOf(code); fills=all; pairs.clear(); index.clear(); remaining.clear();
        if(hideDone) {
            Set<Pairing.Fill> open=Collections.newSetFromMap(new IdentityHashMap<>());
            for(Pairing.Lot l:result.open) { open.add(l.buy); remaining.put(l.buy,l.remaining); }
            fills=new ArrayList<>();
            for(Pairing.Fill f:all) if(open.contains(f)) fills.add(f);
        }
        for(int i=0;i<fills.size();i++) index.put(fills.get(i),i);
        for(Pairing.Pair p:result.pairs) if(index.containsKey(p.buy) && index.containsKey(p.sell)) pairs.add(p);
        range(); cursor=fills.size()-1;
        if(keepId!=null) for(int i=0;i<fills.size();i++) if(fills.get(i).id.equals(keepId)) cursor=i;
        scroller.forceFinished(true); place(); reveal(); notifyCursor(); invalidate();
    }
    /** 현재가 선을 그린다. 세로 범위에 현재가도 들어가게 다시 잡는다. */
    void setQuote(BigDecimal price) { quote=price; range(); notifyCursor(); invalidate(); }
    BigDecimal quote() { return quote; }
    private void range() {
        low=Double.MAX_VALUE; high=-Double.MAX_VALUE;
        for(Pairing.Fill f:fills) { low=Math.min(low,f.price.doubleValue()); high=Math.max(high,f.price.doubleValue()); }
        if(quote!=null) { low=Math.min(low,quote.doubleValue()); high=Math.max(high,quote.doubleValue()); }
        double pad=Math.max((high-low)*.12,high*.01); low-=pad; high+=pad;
    }
    int cursorIndex() { return cursor; }
    void moveCursor(int index) { if(fills.isEmpty()) return; index=Math.max(0,Math.min(fills.size()-1,index)); if(index!=cursor) { cursor=index; scroller.forceFinished(true); reveal(); notifyCursor(); invalidate(); } }
    private void notifyCursor() { if(listener!=null && cursor>=0) listener.moved(fills.get(cursor)); }

    private float left() { return dp(10); }
    private float right() { return getWidth()-dp(62); }
    private float top() { return dp(14); }
    private float bottom() { return getHeight()-dp(26); }
    private float plotWidth() { return Math.max(0,right()-left()); }
    private float x(int i) { return left()+xs[i]-scroll; }
    private float y(BigDecimal price) { return (float)(bottom()-(price.doubleValue()-low)/(high-low)*(bottom()-top())); }
    private float size(long qty) { return dp(5)+dp(2.2f)*(float)Math.min(5,Math.log(1+qty)); }
    /** 표시 하나가 차지하는 가로 절반 폭: 삼각형과 수량 글자 중 넓은 쪽. */
    /** 표시할 수량. 완료된 짝을 숨겼을 때는 산 수량이 아니라 아직 남은 수량이다. */
    private long shown(Pairing.Fill f) { Long r=remaining.get(f); return r==null?f.qty:r; }
    private final Map<Pairing.Fill,Long> remaining=new IdentityHashMap<>();
    private float half(Pairing.Fill f) { return Math.max(size(shown(f)),label.measureText(shown(f)+"")/2); }
    private float maxScroll() { return Math.max(0,contentWidth-plotWidth()); }
    private float clamp(float s) { return Math.max(0,Math.min(maxScroll(),s)); }

    /** 이웃한 표시가 겹치지 않게 놓는다. 화면보다 짧으면 같은 비율로 벌려 폭을 채운다. */
    private void place() {
        int n=fills.size(); xs=new float[n]; contentWidth=0; if(n==0) return;
        float edge=dp(6),gap=dp(6),at=edge+half(fills.get(0)); xs[0]=at;
        for(int i=1;i<n;i++) { at+=half(fills.get(i-1))+gap+half(fills.get(i)); xs[i]=at; }
        float width=plotWidth(),span=xs[n-1]-xs[0],ends=xs[0]+half(fills.get(n-1))+edge;
        if(n==1 || span<=0) { if(width>0) xs[0]=width/2; contentWidth=Math.max(width,ends); scroll=clamp(scroll); return; }
        // fit: 전체가 화면에 딱 들어가는 배율. 기본 배율은 겹치지 않는 간격(1)이고, 체결이 적으면 화면을 채우는 fit이다.
        // 줌은 기본 배율에 곱한다. 전체가 한 화면에 들어올 때까지 줄이고 4배까지 늘린다. 줄이면 표시가 겹칠 수 있다.
        float fit=width>0?(width-ends)/span:1,base=Math.max(1,fit);
        zoom=Math.max(Math.max(.02f,fit/base),Math.min(MAX_ZOOM,zoom));
        float scale=base*zoom; for(int i=1;i<n;i++) xs[i]=xs[0]+(xs[i]-xs[0])*scale;
        contentWidth=Math.max(width,ends+span*scale);
        scroll=clamp(scroll);
    }
    private static final float MAX_ZOOM=4;
    /** 두 손가락으로 벌리고 오므린 배율. 화면을 다시 그려도 앱을 닫기 전까지 유지한다. */
    private static float savedZoom=1; private float zoom=savedZoom; private boolean zooming;
    private final android.view.ScaleGestureDetector scaler=new android.view.ScaleGestureDetector(getContext(),new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        @Override public boolean onScale(android.view.ScaleGestureDetector d) {
            // 손가락 사이 지점이 가리키던 체결이 그 자리에 머물게 넘긴 거리를 맞춘다.
            float focus=d.getFocusX()-left(),before=contentWidth,was=scroll;
            zoom*=d.getScaleFactor(); place(); savedZoom=zoom;
            if(before>0) scroll=clamp((was+focus)*contentWidth/before-focus);
            invalidate(); return true;
        }
    });
    /** 기준 시점이 화면 안에 보이도록 넘긴다. */
    private void reveal() {
        if(cursor<0 || cursor>=xs.length || plotWidth()<=0) return;
        float room=half(fills.get(cursor))+dp(10),at=xs[cursor];
        if(at-room<scroll) scroll=at-room; else if(at+room>scroll+plotWidth()) scroll=at+room-plotWidth();
        scroll=clamp(scroll);
    }

    @Override protected void onMeasure(int w,int h) { setMeasuredDimension(MeasureSpec.getSize(w),(int)dp(300)); }
    @Override protected void onSizeChanged(int w,int h,int ow,int oh) { super.onSizeChanged(w,h,ow,oh); place(); reveal(); }
    @Override public void computeScroll() { if(scroller.computeScrollOffset()) { scroll=clamp(scroller.getCurrX()); postInvalidateOnAnimation(); } }

    @Override protected void onDraw(Canvas c) {
        if(fills.isEmpty() || xs.length!=fills.size()) return;
        line.setPathEffect(null); line.setStyle(Paint.Style.STROKE); label.setTextAlign(Paint.Align.LEFT);
        // 가격 눈금
        line.setColor(GRID); line.setStrokeWidth(dp(1)); label.setColor(MUTED);
        for(int i=0;i<=4;i++) { float gy=top()+(bottom()-top())*i/4; c.drawLine(left(),gy,right(),gy,line);
            c.drawText(Numbers.format(BigDecimal.valueOf(high-(high-low)*i/4).setScale(0,java.math.RoundingMode.HALF_UP)),right()+dp(6),gy+dp(4),label); }
        // 현재가: 파란 점선과 오른쪽 눈금 자리에 가격
        if(quote!=null) { float qy=y(quote); line.setPathEffect(dash); line.setColor(QUOTE); line.setStrokeWidth(dp(1.5f)); c.drawLine(left(),qy,right(),qy,line); line.setPathEffect(null);
            label.setColor(QUOTE); label.setTextAlign(Paint.Align.LEFT); c.drawText(Numbers.format(quote),right()+dp(6),qy-dp(3),label); }
        // 여기부터는 좌우로 넘어가는 내용이라 오른쪽 가격 눈금을 덮지 않게 그래프 폭 안에서만 그린다.
        int saved=c.save(); c.clipRect(left(),0,right(),getHeight());
        // 끝까지 남은 묶음: 매수가에서 오른쪽 끝까지 점선 = 매도 기준선
        line.setPathEffect(dash); line.setStrokeWidth(dp(1.5f));
        for(Pairing.Lot l:result.open) { Integer at=index.get(l.buy); if(at==null) continue;
            float ly=y(l.buy.price); line.setColor(withAlpha(BUY,150)); c.drawLine(x(at),ly,right(),ly,line); }
        line.setPathEffect(null);
        // 짝: 매수 → 매도 실선. 수익은 밝게, 손실은 붉게.
        for(Pairing.Pair p:pairs) {
            Integer bi=index.get(p.buy), si=index.get(p.sell); if(bi==null || si==null) continue;
            line.setColor(p.profit().signum()<0?withAlpha(SELL,170):withAlpha(TEXT,120)); line.setStrokeWidth(dp(1)+dp(.6f)*(float)Math.min(4,Math.log(1+p.qty)));
            c.drawLine(x(bi),y(p.buy.price),x(si),y(p.sell.price),line);
        }
        // 기준 시점
        if(cursor>=0) { line.setColor(CURSOR); line.setStrokeWidth(dp(1.5f)); float cx=x(cursor); c.drawLine(cx,top()-dp(6),cx,bottom(),line);
            fill.setColor(CURSOR); label.setColor(CURSOR); label.setTextAlign(cx>right()-dp(40)?Paint.Align.RIGHT:Paint.Align.LEFT);
            for(Pairing.Lot l:result.heldAt(fills.get(cursor))) { float ly=y(l.buy.price); c.drawCircle(cx,ly,dp(3.5f),fill); c.drawText(l.remaining+"주",cx+(cx>right()-dp(40)?-dp(7):dp(7)),ly-dp(5),label); } }
        // 커서 체결과 현재가의 차이: 체결 가격에서 현재가 선까지 세로 점선과 주당 차이·등락률
        if(cursor>=0 && quote!=null) { Pairing.Fill f=fills.get(cursor); float cx=x(cursor),fy=y(f.price),qy=y(quote);
            BigDecimal per=quote.subtract(f.price); boolean good=f.side.equals("매수")?per.signum()>=0:per.signum()<=0;
            line.setPathEffect(dash); line.setColor(QUOTE); line.setStrokeWidth(dp(1.2f)); c.drawLine(cx,fy,cx,qy,line); line.setPathEffect(null);
            String txt=(per.signum()>0?"+":"")+Numbers.format(per)+(f.price.signum()==0?"":String.format(java.util.Locale.KOREA," %+.1f%%",per.doubleValue()*100/f.price.doubleValue()));
            label.setColor(good?BUY:SELL); boolean leftSide=cx>right()-dp(90); label.setTextAlign(leftSide?Paint.Align.RIGHT:Paint.Align.LEFT);
            c.drawText(txt,cx+(leftSide?-dp(8):dp(8)),(fy+qy)/2+dp(4),label); }
        // 체결 표시와 수량. 화면 밖은 건너뛴다.
        int first=-1,last=-1;
        for(int i=0;i<fills.size();i++) { Pairing.Fill f=fills.get(i); boolean buy=f.side.equals("매수"); float fx=x(i),fy=y(f.price),s=size(shown(f)),h=half(f);
            if(fx+h<left() || fx-h>right()) continue;
            if(fx>=left() && fx<=right()) { if(first<0) first=i; last=i; }
            path.reset(); if(buy) { path.moveTo(fx,fy-s); path.lineTo(fx+s,fy+s*.8f); path.lineTo(fx-s,fy+s*.8f); } else { path.moveTo(fx,fy+s); path.lineTo(fx+s,fy-s*.8f); path.lineTo(fx-s,fy-s*.8f); } path.close();
            fill.setColor(buy?BUY:SELL); fill.setAlpha(f.opening?140:255); c.drawPath(path,fill);
            label.setColor(TEXT); label.setTextAlign(Paint.Align.CENTER); c.drawText(shown(f)+"",fx,buy?fy+s+dp(12):fy-s-dp(4),label);
        }
        c.restoreToCount(saved);
        // 날짜: 화면에 보이는 처음·끝과 기준 시점
        if(first<0) return;
        label.setColor(MUTED); label.setTextAlign(Paint.Align.LEFT); c.drawText(shortDate(fills.get(first)),left(),getHeight()-dp(8),label);
        label.setTextAlign(Paint.Align.RIGHT); c.drawText(shortDate(fills.get(last)),right(),getHeight()-dp(8),label);
        if(cursor>first && cursor<last && x(cursor)>left()+dp(48) && x(cursor)<right()-dp(48)) { label.setColor(CURSOR); label.setTextAlign(Paint.Align.CENTER); c.drawText(shortDate(fills.get(cursor)),x(cursor),getHeight()-dp(8),label); }
    }
    private static String shortDate(Pairing.Fill f) { return f.day.substring(4,6)+"."+f.day.substring(6); }
    private static int withAlpha(int color,int alpha) { return (color&0x00ffffff)|(alpha<<24); }

    private float downX,downY,downScroll; private boolean dragging;
    private void cursorAt(float px) { int best=0; for(int i=1;i<fills.size();i++) if(Math.abs(x(i)-px)<Math.abs(x(best)-px)) best=i; moveCursor(best); }
    private void endTouch() { dragging=false; if(velocity!=null) { velocity.recycle(); velocity=null; } }
    /**
     * 오른쪽 가격 눈금은 터치를 받지 않아 화면이 스크롤된다. 그래프는 누르면 시점을 고르고, 옆으로 끌면 좌우로 넘긴다.
     * 체결이 적어 넘길 것이 없으면 옆으로 끌어 시점을 고른다. 위아래로 끌면 화면 스크롤에 넘긴다.
     */
    @Override public boolean onTouchEvent(MotionEvent e) {
        if(fills.isEmpty()) return false;
        int slop=android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN && e.getX()>right()) return false;
        scaler.onTouchEvent(e);
        // 두 손가락은 줌이다. 줌을 한 번 시작하면 손을 다 뗄 때까지 넘기기·시점 고르기를 하지 않는다.
        if(e.getPointerCount()>1 || scaler.isInProgress()) { zooming=true; dragging=false; scroller.forceFinished(true); getParent().requestDisallowInterceptTouchEvent(true); }
        if(zooming && e.getActionMasked()!=MotionEvent.ACTION_DOWN) {
            if(e.getActionMasked()==MotionEvent.ACTION_UP || e.getActionMasked()==MotionEvent.ACTION_CANCEL) { zooming=false; endTouch(); }
            return true;
        }
        if(velocity!=null) velocity.addMovement(e);
        switch(e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                zooming=false; scroller.forceFinished(true); endTouch(); velocity=VelocityTracker.obtain(); velocity.addMovement(e);
                downX=e.getX(); downY=e.getY(); downScroll=scroll; return true;
            case MotionEvent.ACTION_MOVE:
                float dx=Math.abs(e.getX()-downX),dy=Math.abs(e.getY()-downY);
                if(!dragging && dx>slop && dx>dy) { dragging=true; getParent().requestDisallowInterceptTouchEvent(true); }
                if(dragging) { if(maxScroll()>0) { scroll=clamp(downScroll-(e.getX()-downX)); invalidate(); } else cursorAt(e.getX()); }
                return true;
            case MotionEvent.ACTION_UP:
                if(!dragging) { cursorAt(e.getX()); performClick(); }
                else if(maxScroll()>0 && velocity!=null) { velocity.computeCurrentVelocity(1000);
                    scroller.fling((int)scroll,0,(int)-velocity.getXVelocity(),0,0,(int)maxScroll(),0,0); postInvalidateOnAnimation(); }
                endTouch(); return true;
            default: endTouch(); return true;
        }
    }
    @Override public boolean performClick() { return super.performClick(); }
}
