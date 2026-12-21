package cn.lkx.kami.service;

import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;

public record SmsPhoneFormat(String display, String local) {
    private static final PhoneNumberUtil NUMBERS = PhoneNumberUtil.getInstance();

    static SmsPhoneFormat from(String phone) {
        if (phone == null || phone.isBlank()) return new SmsPhoneFormat("—", null);
        String international = phone.startsWith("+") ? phone : "+" + phone;
        try {
            var number = NUMBERS.parse(international, "ZZ");
            if (!NUMBERS.isValidNumber(number)) return new SmsPhoneFormat(international, null);
            String local = NUMBERS.format(number, PhoneNumberUtil.PhoneNumberFormat.NATIONAL)
                    .replaceAll("[^0-9]", "");
            String national = NUMBERS.getNationalSignificantNumber(number);
            if (number.getCountryCode() == 1 && national.length() == 10) {
                return new SmsPhoneFormat("+1 (" + national.substring(0, 3) + ") "
                        + national.substring(3, 6) + " " + national.substring(6, 8) + " " + national.substring(8), local);
            }
            String display = NUMBERS.format(number, PhoneNumberUtil.PhoneNumberFormat.INTERNATIONAL);
            // Only wrap a prefix when the numbering metadata identifies one.
            int prefixLength = Math.max(NUMBERS.getLengthOfGeographicalAreaCode(number),
                    NUMBERS.getLengthOfNationalDestinationCode(number));
            if (prefixLength > 0) {
                String country = "+" + number.getCountryCode();
                String grouped = display.substring(country.length()).stripLeading();
                String prefix = national.substring(0, prefixLength);
                if (grouped.startsWith(prefix) && grouped.length() > prefixLength
                        && !Character.isDigit(grouped.charAt(prefixLength))) {
                    display = country + " (" + prefix + ") "
                            + grouped.substring(prefixLength).replaceFirst("^[ -]+", "");
                }
            }
            return new SmsPhoneFormat(display, local);
        } catch (NumberParseException invalid) {
            return new SmsPhoneFormat(phone, null);
        }
    }
}
