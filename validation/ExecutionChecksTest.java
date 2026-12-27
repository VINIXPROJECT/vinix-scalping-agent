package com.marketai.broker;
public class ExecutionChecksTest {
    static int n;
    static void check(boolean condition) { if (!condition) throw new AssertionError("Check " + (n+1)); n++; }
    public static void main(String[] args) {
        check(ExecutionChecks.validFill(0,65,20,100,"open"));
        check(ExecutionChecks.validFill(20,65,20,100,"cancelled"));
        check(ExecutionChecks.validFill(20,65,65,100,"complete"));
        check(!ExecutionChecks.validFill(20,65,19,100,"open"));
        check(!ExecutionChecks.validFill(0,65,66,100,"complete"));
        check(!ExecutionChecks.validFill(0,65,20,100,"complete"));
        check(!ExecutionChecks.validFill(0,65,20,Double.NaN,"open"));
        check(!ExecutionChecks.validFill(0,65,20,100,"rejected"));
        check(ExecutionChecks.entryAllowed(100,100,65,10000,0));
        check(!ExecutionChecks.entryAllowed(100,100,65,1000,0));
        check(!ExecutionChecks.entryAllowed(101,100,65,10000,0));
        check(!ExecutionChecks.entryAllowed(100,100,65,10000,-900));
        check(!ExecutionChecks.entryAllowed(100,0,65,10000,0));
        check(!ExecutionChecks.entryAllowed(100,100,65,Double.NaN,0));
        System.out.println(n + " checks passed");
    }
}
