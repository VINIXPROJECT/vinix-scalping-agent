package com.marketai.autonomy;
import java.util.List;
public final class Momentum {
    private Momentum(){}
    public record Result(boolean eligible,double score){}
    public record Metrics(double ema9,double ema20,double rsi){}
    public static Metrics metrics(List<Double> prices){
        if(prices.size()<21)return null;
        double fast=ema(prices,9),slow=ema(prices,20),gain=0,loss=0;
        for(int i=prices.size()-14;i<prices.size();i++){double d=prices.get(i)-prices.get(i-1);gain+=Math.max(0,d);loss+=Math.max(0,-d);}
        double rsi=loss==0?(gain==0?50:100):100-100/(1+gain/loss);
        return new Metrics(fast,slow,rsi);
    }
    public static Result evaluate(List<Double> prices){
        var m=metrics(prices); if(m==null)return new Result(false,0);
        double last=prices.get(prices.size()-1);return new Result(m.ema9()>m.ema20()&&last>m.ema9()&&m.rsi()>=55&&m.rsi()<=75,m.rsi());
    }
    private static double ema(List<Double> p,int n){double v=p.get(0),a=2.0/(n+1);for(double x:p)v+=a*(x-v);return v;}
}
