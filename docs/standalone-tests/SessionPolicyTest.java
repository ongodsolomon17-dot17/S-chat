package com.stech.schat.service;
import java.time.*; import static com.stech.schat.service.SessionPolicy.*;
public class SessionPolicyTest {
  static int ok=0,bad=0; static void eq(String n,Object a,Object b){ if(a.equals(b)) ok++; else {bad++; System.out.println("FAIL "+n+": "+a+" != "+b);} }
  public static void main(String[] x){
    Instant now=Instant.parse("2026-12-25T12:00:00Z"), created=now.minus(Duration.ofDays(2)), exp=now.plus(Duration.ofDays(5));
    Duration max=Duration.ofDays(90), grace=Duration.ofSeconds(10);
    // normal rotation
    eq("rotate", decide(false,exp,created,max,"B","A",now.minusSeconds(3600),"B",now,grace), Decision.ROTATE);
    // two tabs: old token A presented 3s after rotation -> grace
    eq("grace", decide(false,exp,created,max,"B","A",now.minusSeconds(3),"A",now,grace), Decision.GRACE);
    // old token A presented 11s after rotation -> theft assumed
    eq("reuse late", decide(false,exp,created,max,"B","A",now.minusSeconds(11),"A",now,grace), Decision.REUSE);
    // token two generations old
    eq("reuse old", decide(false,exp,created,max,"C","B",now.minusSeconds(2),"A",now,grace), Decision.REUSE);
    // unknown token
    eq("reuse unknown", decide(false,exp,created,max,"B","A",now.minusSeconds(2),"Z",now,grace), Decision.REUSE);
    // no previous token yet (fresh session) + wrong token
    eq("reuse no prev", decide(false,exp,created,max,"A",null,null,"Z",now,grace), Decision.REUSE);
    // revoked wins over everything, even a valid token
    eq("revoked", decide(true,exp,created,max,"B","A",null,"B",now,grace), Decision.REVOKED);
    // sliding expiry passed
    eq("expired", decide(false,now.minusSeconds(1),created,max,"B","A",null,"B",now,grace), Decision.EXPIRED);
    // absolute max lifetime passed even though sliding window is fresh
    eq("max life", decide(false,exp,now.minus(Duration.ofDays(91)),max,"B","A",null,"B",now,grace), Decision.EXPIRED);
    // exactly at grace boundary still tolerated
    eq("grace edge", decide(false,exp,created,max,"B","A",now.minusSeconds(10),"A",now,grace), Decision.GRACE);
    System.out.println("passed="+ok+" failed="+bad);
  }
}
