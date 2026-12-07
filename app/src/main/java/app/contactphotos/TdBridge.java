package app.contactphotos;

import org.drinkless.tdlib.Client;
import org.drinkless.tdlib.TdApi;

/** Raw-typed bridge so Kotlin does not depend on TdApi.Function generics. */
public class TdBridge {
    public interface Callback { void done(TdApi.Object result); }

    @SuppressWarnings({"rawtypes", "unchecked"})
    public static void send(Client client, Object request, final Callback cb) {
        client.send((TdApi.Function) request, new Client.ResultHandler() {
            @Override
            public void onResult(TdApi.Object r) { cb.done(r); }
        });
    }
}
