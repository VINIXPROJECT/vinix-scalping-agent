package com.marketai.broker;
public class V7RiskSmoke {
 public static void main(String[] args){var r=new RiskLimits(5000,250,500,5);check(r.allowed(100,100,50,5000,0));check(!r.allowed(100,100,51,10000,0));check(!r.allowed(100,100,50,4999,0));check(!r.allowed(100,100,50,5000,-300));check(!r.allowed(Double.NaN,100,50,5000,0));check(!r.allowed(101,100,40,5000,0));check(ExecutionChecks.validFill(10,50,25,100,"open"));check(!ExecutionChecks.validFill(25,50,10,100,"open"));System.out.println("8 checks passed");}
 static void check(boolean v){if(!v)throw new AssertionError();}
}
