package io.github.lokiafro.hoellenwecker;

import android.content.Context;
import android.security.KeyChain;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.net.URI;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedKeyManager;

final class Api {
    private Api() {}

    static URI origin(String input) throws Exception {
        URI uri = new URI(input.trim());
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))
                || uri.getPort() == 0 || uri.getPort() > 65535) {
            throw new IllegalArgumentException("Enter an HTTPS origin with its port.");
        }
        int port = uri.getPort() == -1 ? 16666 : uri.getPort();
        return new URI("https", null, uri.getHost(), port, null, null, null);
    }

    static JSONObject request(Context context, String origin, String alias, String action,
                              JSONObject body) throws Exception {
        PrivateKey key = KeyChain.getPrivateKey(context, alias);
        X509Certificate[] chain = KeyChain.getCertificateChain(context, alias);
        if (key == null || chain == null || chain.length == 0) {
            throw new IOException("Select the phone certificate again in Connection settings.");
        }
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(new KeyManager[]{new ClientIdentity(key, chain)}, null, null);

        HttpsURLConnection connection = (HttpsURLConnection) URI.create(origin)
                .resolve("/v1/" + action).toURL().openConnection(Proxy.NO_PROXY);
        try {
            connection.setSSLSocketFactory(ssl.getSocketFactory());
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(4000);
            if (body != null) {
                byte[] encoded = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setFixedLengthStreamingMode(encoded.length);
                try (var stream = connection.getOutputStream()) {
                    stream.write(encoded);
                }
            }

            int status = connection.getResponseCode();
            if (status == 409) {
                throw new IOException("The run changed. Refresh and try again.");
            }
            if (status != 200) {
                throw new IOException("Server returned HTTP " + status + ".");
            }
            try (InputStream stream = connection.getInputStream()) {
                ByteArrayOutputStream response = new ByteArrayOutputStream();
                byte[] buffer = new byte[512];
                while (true) {
                    int count = stream.read(buffer);
                    if (count == -1) {
                        break;
                    }
                    if (response.size() + count > 4096) {
                        throw new IOException("Server response is too large.");
                    }
                    response.write(buffer, 0, count);
                }
                return new JSONObject(new String(response.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }

    private static final class ClientIdentity extends X509ExtendedKeyManager {
        private static final String ALIAS = "phone";
        private final PrivateKey key;
        private final X509Certificate[] chain;

        ClientIdentity(PrivateKey key, X509Certificate[] chain) {
            this.key = key;
            this.chain = chain;
        }

        @Override public String[] getClientAliases(String type, Principal[] issuers) {
            return key.getAlgorithm().equalsIgnoreCase(type) ? new String[]{ALIAS} : null;
        }

        @Override public String chooseClientAlias(String[] types, Principal[] issuers, Socket socket) {
            for (String type : types) {
                if (getClientAliases(type, issuers) != null) {
                    return ALIAS;
                }
            }
            return null;
        }

        @Override public String chooseEngineClientAlias(String[] types, Principal[] issuers,
                                                        SSLEngine engine) {
            return chooseClientAlias(types, issuers, null);
        }

        @Override public String[] getServerAliases(String type, Principal[] issuers) {
            return null;
        }

        @Override public String chooseServerAlias(String type, Principal[] issuers, Socket socket) {
            return null;
        }

        @Override public X509Certificate[] getCertificateChain(String alias) {
            return ALIAS.equals(alias) ? chain.clone() : null;
        }

        @Override public PrivateKey getPrivateKey(String alias) {
            return ALIAS.equals(alias) ? key : null;
        }
    }
}
