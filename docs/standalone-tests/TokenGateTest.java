package com.stech.schat.security;
import java.time.Instant; import java.util.Date;
public class TokenGateTest {
  static int ok=0,bad=0; static void eq(String n,Object a,Object b){ if(java.util.Objects.equals(a,b)) ok++; else {bad++; System.out.println("FAIL "+n+": "+a+" != "+b);} }
  public static void main(String[] x){
    Instant t=Instant.parse("2026-12-26T10:00:00Z"); Date before=Date.from(t.minusSeconds(60)), same=Date.from(t.plusMillis(400)), after=Date.from(t.plusSeconds(5));
    eq("healthy", TokenGate.denyReason(true,true,"USER",null,"USER",after), null);
    eq("unknown user", TokenGate.denyReason(false,false,null,null,"USER",after), "Account unavailable");
    eq("suspended/deleted", TokenGate.denyReason(true,false,"USER",null,"USER",after), "Account unavailable");
    eq("demoted admin", TokenGate.denyReason(true,true,"USER",null,"ADMIN",after), "Session updated. Please sign in again.");
    eq("promoted user", TokenGate.denyReason(true,true,"ADMIN",null,"USER",after), "Session updated. Please sign in again.");
    eq("issued before revoke", TokenGate.denyReason(true,true,"USER",t,"USER",before), "Session ended. Please sign in again.");
    eq("issued same second as revoke is kept", TokenGate.denyReason(true,true,"USER",t,"USER",same), null);
    eq("issued after revoke", TokenGate.denyReason(true,true,"USER",t,"USER",after), null);
    eq("developer healthy", TokenGate.denyReason(true,true,null,null,null,after), null);
    eq("developer suspended", TokenGate.denyReason(true,false,null,t,null,after), "Account unavailable");
    eq("developer old token after reset", TokenGate.denyReason(true,true,null,t,null,before), "Session ended. Please sign in again.");
    eq("missing iat tolerated", TokenGate.denyReason(true,true,"USER",t,"USER",null), null);
    System.out.println("passed="+ok+" failed="+bad);
  }
}
