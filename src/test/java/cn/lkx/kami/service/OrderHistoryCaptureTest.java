package cn.lkx.kami.service;
import cn.lkx.kami.client.KamiClient;
import cn.lkx.kami.config.KamiProperties;
import cn.lkx.kami.domain.*;
import cn.lkx.kami.support.*;
import cn.lkx.kami.provider.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import java.util.function.Function;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class OrderHistoryCaptureTest {
 @Test void capturesVerifiedEmailAndOriginalPlatformOnlyWhenCreatingNewOrder(){
  var repo=mock(OrderRepository.class);var crypto=mock(CryptoService.class);var cards=mock(PlatformCards.class);var channels=mock(ChannelOrderService.class);var history=mock(RechargeHistory.class);
  var service=new OrderService(repo,mock(KamiClient.class),crypto,mock(RateLimitRegistry.class),mock(OrderUpdater.class),new ObjectMapper(),new KamiProperties());
  ReflectionTestUtils.setField(service,"platformCards",cards);ReflectionTestUtils.setField(service,"channelOrders",channels);ReflectionTestUtils.setField(service,"rechargeHistory",history);
  when(cards.forRedemption(eq("GPT_ORIGINAL"),any(),any())).thenAnswer(invocation->{Function<PlatformCards.MappedCard,Object> action=invocation.getArgument(2);return action.apply(new PlatformCards.MappedCard("charles","UPSTREAM",20));});
  when(crypto.fingerprint("UPSTREAM")).thenReturn("hash");when(repo.findByCardHash("hash")).thenReturn(Optional.empty());
  when(channels.verifyRawCard("charles","UPSTREAM")).thenReturn(new ChannelCard("GPT Plus","available","masked"));when(channels.verifyRawSession("charles","UPSTREAM","{}")).thenReturn(new ChannelSession("verified@example.com","account","free"));
  final Order[] inserted=new Order[1];doAnswer(invocation->{Order order=invocation.getArgument(0);order.setId(42L);inserted[0]=order;return null;}).when(repo).insert(any());
  service.create("GPT_ORIGINAL","{}");verify(history).created(42L,"GPT_ORIGINAL","verified@example.com");
  when(repo.findByCardHash("hash")).thenReturn(Optional.of(inserted[0]));service.create("GPT_ORIGINAL","{}");verifyNoMoreInteractions(history);
 }
}
