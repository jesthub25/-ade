package com.iade.ban;

import java.util.Collection;
import java.util.Map;

/** Cok sayida hedefi tek seferde sorgulayabilen ban sistemi (veritabani okuyanlar icin). */
public interface BatchBanProvider extends BanProvider {

    /**
     * Banli hedefleri "found" haritasina ekler.
     *
     * @return true: haritaya girmeyenler kesin olarak banli degil; false: onlarin durumu belirsiz
     * @throws Exception sorgu yapilamadi; hedeflerin hepsi belirsiz
     */
    boolean queryAll(Collection<BanTarget> targets, Map<BanTarget, BanInfo> found) throws Exception;
}
