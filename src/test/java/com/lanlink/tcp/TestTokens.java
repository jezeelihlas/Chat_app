package com.lanlink.tcp;

import com.lanlink.security.Role;
import com.lanlink.security.TokenStore;

import java.net.InetAddress;

/** Session tokens for tests, issued straight into the shared store the NIO server checks. */
final class TestTokens {
    private TestTokens() { }

    static String issue(String username) {
        return TokenStore.shared().issue(username, Role.USER, InetAddress.getLoopbackAddress()).token();
    }
}
