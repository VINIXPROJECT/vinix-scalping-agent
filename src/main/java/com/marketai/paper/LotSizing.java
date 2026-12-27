package com.marketai.paper;
public final class LotSizing {
 private LotSizing(){}
 public record Budget(int eligibleLots,int quantity,double riskPerLot,double availableRisk,double capitalPerLot,double maximumPremium,boolean affordable){}
 public static int quantity(double entry,double stop,int lot,double capital,double risk){
  if(lot<=0||!Double.isFinite(entry)||!Double.isFinite(stop)||!Double.isFinite(capital)||!Double.isFinite(risk)||entry<=0||stop>=entry||stop<0||capital<=0||risk<=0)return 0;
  return (int)Math.min(Integer.MAX_VALUE/lot,Math.min(Math.floor((risk+1e-8)/((entry-stop)*lot)),Math.floor(capital/(entry*lot))))*lot;
 }
 public static double stop(double entry){return Math.round(entry*95)/100.0;}
 public static Budget budget(double entry,int lot,double capital,double risk){
  risk=Math.max(0,risk);
  int qty=quantity(entry,stop(entry),lot,capital,risk);
  // Conservative cent-rounded ceiling allowing for stop rounding by half a cent.
  double max=lot>0&&risk>0?Math.max(0,Math.floor(Math.min(capital/lot,(risk/lot-0.005)/0.05)*100)/100):0;
  return new Budget(lot>0?qty/lot:0,qty,Math.round((entry-stop(entry))*lot*100)/100.0,risk,Math.round(entry*lot*100)/100.0,max,qty>0);
 }
}
