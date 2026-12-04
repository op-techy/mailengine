package com.mailengine.mailengine.util;

import java.util.Locale;

/** The one spelling of an email address used for lookups: trimmed and lower-cased. */
public final class EmailAddresses {

    private EmailAddresses() {
    }

    /** @return the address trimmed and lower-cased; {@code ""} for {@code null} */
    public static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }
}
