package org.localledger.module;

import org.localledger.autobook.PaymentParser;
import org.localledger.autobook.ListRecency;

public final class CoreTest {
    static void eq(Object a,Object b,String label){if(!a.equals(b))throw new AssertionError(label+" expected="+b+" actual="+a);}
    static void yes(boolean v,String label){if(!v)throw new AssertionError(label);}
    static PaymentParser.Result card(String time){return new PaymentParser.Result(1,"测试商户","","支付宝",PaymentParser.KIND_PAYMENT,false,"",time);}
    public static void main(String[] args){int tests=0;
        eq(Csv.money(0),"0.00","zero");eq(Csv.money(100),"1.00","money");eq(Csv.money(100000000),"1000000.00","max");tests+=3;
        eq(Csv.cell("plain"),"\"plain\"","csv plain");eq(Csv.cell("a,\"b\""),"\"a,\"\"b\"\"\"","csv quote");
        eq(Csv.cell("=1+1"),"\"'=1+1\"","formula neutralized");eq(Csv.cell(" +1"),"\"' +1\"","leading formula");tests+=4;
        String h=SessionGate.hash("sensitive test string");yes(SessionGate.validHash(h),"sha256");tests++;
        PaymentParser.Result r=PaymentParser.parse(PaymentParser.ALIPAY,java.util.Arrays.asList("支付成功","¥1.00","拼多多平台商户"),false);
        yes(r!=null&&r.cents==100,"payment parser link");tests++;
        yes(!r.review&&SessionGate.maySettleEarly(java.util.Arrays.asList(r)),"single confirmed may settle early");tests++;
        PaymentParser.Result review=PaymentParser.parse(PaymentParser.ALIPAY,java.util.Arrays.asList("支付成功","¥1.00"),false);
        yes(review!=null&&review.review,"missing merchant is held for review");tests++;
        yes(!SessionGate.maySettleEarly(java.util.Arrays.asList(review)),"review keeps the 400ms floor");tests++;
        yes(!SessionGate.maySettleEarly(java.util.Arrays.asList(r,r)),"a list keeps the 400ms floor");tests++;
        yes(!SessionGate.maySettleEarly(null),"null keeps the 400ms floor");tests++;
        java.util.Calendar clock=java.util.Calendar.getInstance();
        clock.set(java.util.Calendar.HOUR_OF_DAY,11);clock.set(java.util.Calendar.MINUTE,45);
        clock.set(java.util.Calendar.SECOND,0);clock.set(java.util.Calendar.MILLISECOND,0);
        long now=clock.getTimeInMillis();
        yes(ListRecency.recent(card("11:42"),now,ListRecency.WINDOW_MS),"3-minute-old list card is recent");tests++;
        yes(!ListRecency.recent(card("10:22"),now,ListRecency.WINDOW_MS),"83-minute-old card is history");tests++;
        yes(!ListRecency.recent(card("11:14"),now,ListRecency.WINDOW_MS),"31-minute-old card is history");tests++;
        yes(!ListRecency.recent(card("昨天 11:42"),now,ListRecency.WINDOW_MS),"yesterday card is history");tests++;
        yes(!ListRecency.recent(card("12:10"),now,ListRecency.WINDOW_MS),"future clock label is rejected");tests++;
        yes(ListRecency.recent(card(""),now,ListRecency.WINDOW_MS),"a success page without a clock stays");tests++;
        clock.set(java.util.Calendar.HOUR_OF_DAY,0);clock.set(java.util.Calendar.MINUTE,5);
        yes(ListRecency.recent(card("23:58"),clock.getTimeInMillis(),ListRecency.WINDOW_MS),"23:58 is recent just after midnight");tests++;
        SessionGate g=new SessionGate();String fp=SessionGate.fingerprint(PaymentParser.ALIPAY,r);
        yes(g.observe(fp,10000,0)==null,"first sample");tests++;
        yes(g.pending(),"first sample awaits confirmation");tests++;
        String key=g.observe(fp,10350,0);yes(key==null,"350ms without quiet is still too early");tests++;
        eq(g.waitHint(10350),50L,"waitHint counts down to hard floor");tests++;
        key=g.observe(fp,10400,0);yes(key!=null&&key.matches("page:[a-f0-9-]{36}"),"400ms settles");tests++;
        yes(!g.pending(),"settled page no longer pending");tests++;
        eq(g.observe(fp,12000,0),key,"same page same key");tests++;
        String other=SessionGate.hash("other safe page");yes(g.observe(other,13000,0)==null,"new page needs sample");tests++;
        String k2=g.observe(other,13900,0);yes(k2!=null&&!k2.equals(key),"new page gets new key");tests++;
        SessionGate fast=new SessionGate();String quick=SessionGate.hash("quick settle page");
        yes(fast.observe(quick,20000,999)==null,"quick first sample");tests++;
        yes(fast.observe(quick,20299,999)==null,"299ms is still too early");tests++;
        yes(fast.observe(quick,20300,119)==null,"300ms needs a quiet event stream");tests++;
        yes(fast.observe(quick,20300,120)!=null,"300ms settles when events are quiet");tests++;
        SessionGate quietWait=new SessionGate();String late=SessionGate.hash("late settle page");
        yes(quietWait.observe(late,30000,0)==null,"late first sample");tests++;
        eq(quietWait.waitHint(30050),250L,"waitHint uses quiet window");tests++;
        eq(quietWait.waitHint(30290),10L,"waitHint never negative");tests++;
        eq(quietWait.waitHint(30300),100L,"waitHint falls back to hard floor");tests++;
        eq(quietWait.waitHint(30400),0L,"waitHint zero once settled");tests++;
        g.absent(15000);g.absent(18100);yes(g.activeKey().isEmpty(),"three second absence clears");tests++;
        g=new SessionGate(h,"page:12345678-1234-1234-1234-123456789abc");eq(g.activeHash(),h,"persisted active hash");tests++;
        yes(!SessionGate.validHash("../status.json")&&!SessionGate.validHash(""),"reject untrusted hash");tests++;
        boolean bad=false;try{Csv.money(-1);}catch(IllegalArgumentException e){bad=true;}yes(bad,"negative export rejected");tests++;
        System.out.println("Core assertions: "+tests);
    }
}
