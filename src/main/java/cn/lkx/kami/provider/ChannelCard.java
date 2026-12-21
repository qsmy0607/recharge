package cn.lkx.kami.provider;

import java.time.Instant;

public record ChannelCard(String productName, String status, String masked, String emailMasked,
                          String rechargeStatus, Integer usdValue, Instant completedAt, boolean easySub, boolean allowExistingPlus) {
    public ChannelCard(String name,String status,String masked,String email,String recharge,Integer usd,Instant completed,boolean easySub){
        this(name,status,masked,email,recharge,usd,completed,easySub,false);
    }
    public ChannelCard(String name,String status,String masked,String email,String recharge,Integer usd,Instant completed){
        this(name,status,masked,email,recharge,usd,completed,false);
    }
    public ChannelCard(String productName,String status,String masked,String emailMasked,String rechargeStatus,Integer usdValue){
        this(productName,status,masked,emailMasked,rechargeStatus,usdValue,null);
    }
    public ChannelCard(String productName, String status, String masked, String emailMasked, String rechargeStatus) {
        this(productName, status, masked, emailMasked, rechargeStatus, null);
    }
    public ChannelCard(String productName, String status, String masked) {
        this(productName,status,masked,null,null);
    }
}
