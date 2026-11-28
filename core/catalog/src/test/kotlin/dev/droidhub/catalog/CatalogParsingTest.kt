package dev.droidhub.catalog

import dev.droidhub.model.Abi
import dev.droidhub.model.ChecksumAlgo
import dev.droidhub.model.ImageFlavor
import dev.droidhub.model.ImageStatus
import dev.droidhub.model.ReleaseChannel
import dev.droidhub.model.TriState
import dev.droidhub.platform.HostArch
import dev.droidhub.platform.HostInfo
import dev.droidhub.platform.HostOs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val WIN_X64 = HostInfo(HostOs.WINDOWS, HostArch.X86_64)
private val LINUX_ARM = HostInfo(HostOs.LINUX, HostArch.ARM64)

class SdkRepositoryParserTest {
    private val site = """<?xml version='1.0' encoding='utf-8'?>
<sys-img:sdk-sys-img xmlns:sys-img="http://schemas.android.com/sdk/android/repo/sys-img2/03" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <license id="android-sdk-license" type="text">Terms text</license>
  <channel id="channel-0">stable</channel><channel id="channel-1">beta</channel>
  <remotePackage path="system-images;android-34;google_apis_playstore;x86_64">
    <type-details xsi:type="sys-img:sysImgDetailsType">
      <api-level>34</api-level>
      <tag><id>google_apis_playstore</id><display>Google Play</display></tag>
      <abi>x86_64</abi>
    </type-details>
    <revision><major>4</major></revision>
    <display-name>Google Play Intel x86_64 Atom System Image</display-name>
    <uses-license ref="android-sdk-license"/>
    <dependencies><dependency path="emulator"><min-revision><major>29</major><minor>1</minor><micro>11</micro></min-revision></dependency></dependencies>
    <channelRef ref="channel-0"/>
    <archives><archive><complete><size>720</size><checksum type="sha1">abc123</checksum><url>x86_64-34_r04.zip</url></complete></archive></archives>
  </remotePackage>
  <remotePackage path="system-images;android-34;google_apis_playstore;x86_64">
    <type-details xsi:type="sys-img:sysImgDetailsType"><api-level>34</api-level><tag><id>google_apis_playstore</id><display>Google Play</display></tag><abi>x86_64</abi></type-details>
    <revision><major>9</major></revision>
    <display-name>newer on beta</display-name>
    <channelRef ref="channel-1"/>
    <archives><archive><complete><size>800</size><checksum type="sha1">def</checksum><url>beta.zip</url></complete></archive></archives>
  </remotePackage>
  <remotePackage path="system-images;android-37.2-beta3;google_apis_ps16k;arm64-v8a">
    <type-details xsi:type="sys-img:sysImgDetailsType"><api-level>37.2</api-level><tag><id>google_apis_ps16k</id><display>Google APIs 16KB</display></tag><abi>arm64-v8a</abi></type-details>
    <revision><major>2</major></revision>
    <display-name>Preview</display-name>
    <channelRef ref="channel-0"/>
    <archives><archive><complete><size>1</size><url>arm.zip</url></complete></archive></archives>
  </remotePackage>
  <remotePackage path="system-images;android-10;default;x86">
    <type-details xsi:type="sys-img:sysImgDetailsType"><api-level>10</api-level><tag><id>default</id></tag><abi>x86</abi></type-details>
    <revision><major>5</major></revision>
    <display-name>Old</display-name>
    <channelRef ref="channel-0"/>
    <archives><archive><complete><size>75</size><url>https://other.example/x86-10.zip</url></complete></archive></archives>
  </remotePackage>
</sys-img:sdk-sys-img>"""
    private val siteUrl = "https://dl.google.com/android/repository/sys-img/google_apis/sys-img2-4.xml"

    @Test
    fun `parses image facts from published metadata`() {
        val parsed = SdkRepositoryParser.parseSysImgSite(site, siteUrl, WIN_X64)
        val play = parsed.images.first { it.id.contains("android-34") }
        assertEquals(34, play.apiLevel)
        assertEquals("14", play.androidVersion)
        assertEquals(Abi.X86_64, play.abi)
        assertEquals(ImageFlavor.GOOGLE_PLAY, play.flavor)
        assertEquals(TriState.YES, play.hasGms)
        assertEquals(TriState.YES, play.hasPlayStore)
        assertEquals("29.1.11", play.minEmulatorRevision)
        assertEquals(ChecksumAlgo.SHA1, play.checksum?.algo)
        assertEquals("Terms text", parsed.licenses["android-sdk-license"])
    }

    @Test
    fun `every tag on a package counts, and an extension API level keeps its number`() {
        val xml = """<x xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
          <remotePackage path="system-images;android-35-ext15;android-automotive;x86_64">
            <type-details xsi:type="sys-img:sysImgDetailsType"><api-level>35x</api-level>
              <tag><id>android-automotive</id><display>Automotive</display></tag>
              <tag><id>google_apis</id><display>Google APIs</display></tag>
              <abi>x86_64</abi></type-details>
            <revision><major>1</major></revision>
            <archives><archive><complete><size>1</size><url>car.zip</url></complete></archive></archives>
          </remotePackage></x>"""
        val car = SdkRepositoryParser.parseSysImgSite(xml, siteUrl, WIN_X64).images.single()
        assertEquals(35, car.apiLevel)
        assertEquals("15", car.androidVersion)
        assertEquals("35-ext15", car.apiLabel)
        assertEquals("Automotive Google APIs", car.sdkTagDisplay)
        assertEquals(TriState.YES, car.hasGms)
        assertEquals(TriState.NO, car.hasPlayStore)
        assertEquals(ImageFlavor.GOOGLE_APIS, car.flavor)
    }

    @Test
    fun `relative URLs resolve against the site, absolute ones stay`() {
        val parsed = SdkRepositoryParser.parseSysImgSite(site, siteUrl, WIN_X64).images
        assertEquals(
            "https://dl.google.com/android/repository/sys-img/google_apis/x86_64-34_r04.zip",
            parsed.first { it.id.contains("android-34") }.downloadUrl,
        )
        assertEquals("https://other.example/x86-10.zip", parsed.first { it.id.contains("android-10") }.downloadUrl)
    }

    @Test
    fun `duplicate path prefers the stable channel over a newer beta`() {
        val images = SdkRepositoryParser.parseSysImgSite(site, siteUrl, WIN_X64).images.filter { it.id.contains("android-34") }
        assertEquals(1, images.size)
        assertEquals("4", images.single().buildNumber)
        assertEquals(ReleaseChannel.STABLE, images.single().channel)
    }

    @Test
    fun `beta in the API path is treated as preview even on stable channel`() {
        val preview = SdkRepositoryParser.parseSysImgSite(site, siteUrl, WIN_X64).images.first { it.id.contains("37.2") }
        assertEquals(ReleaseChannel.BETA, preview.channel)
        assertEquals(ImageStatus.EXPERIMENTAL, preview.baseStatus)
        assertEquals("37.2-beta3", preview.apiLabel)
        assertEquals(37, preview.apiLevel)
        assertTrue(preview.pageSize16k)
    }

    private val repo = """<?xml version='1.0' encoding='utf-8'?>
<sdk:sdk-repository xmlns:sdk="x" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <channel id="channel-0">stable</channel>
  <remotePackage path="emulator">
    <revision><major>37</major><minor>2</minor><micro>13</micro></revision>
    <display-name>Android Emulator</display-name>
    <channelRef ref="channel-0"/>
    <archives>
      <archive><complete><size>1</size><url>emu-win.zip</url></complete><host-os>windows</host-os><host-arch>x64</host-arch></archive>
      <archive><complete><size>2</size><url>emu-linux.zip</url></complete><host-os>linux</host-os><host-arch>x64</host-arch></archive>
      <archive><complete><size>3</size><url>emu-mac-arm.zip</url></complete><host-os>macosx</host-os><host-arch>aarch64</host-arch></archive>
    </archives>
  </remotePackage>
  <remotePackage path="platforms;android-4">
    <revision><major>3</major></revision>
    <display-name>Android SDK Platform 4</display-name>
    <channelRef ref="channel-0"/>
    <archives><archive><complete><size>9</size><url>android-1.6.zip</url></complete></archive></archives>
  </remotePackage>
</sdk:sdk-repository>"""
    private val repoUrl = "https://dl.google.com/android/repository/repository2-4.xml"

    @Test
    fun `emulator availability depends on the host's published archive`() {
        val win = SdkRepositoryParser.parseRepository(repo, repoUrl, WIN_X64).tools
        assertTrue(SdkRepositoryParser.emulatorPublishedFor(win))
        assertEquals("https://dl.google.com/android/repository/emu-win.zip", win.first { it.path == "emulator" }.archive?.url)

        // Google publishes no linux/aarch64 emulator: this must be reported, not papered over.
        val arm = SdkRepositoryParser.parseRepository(repo, repoUrl, LINUX_ARM).tools
        assertFalse(SdkRepositoryParser.emulatorPublishedFor(arm))
    }

    @Test
    fun `platform API levels are extracted separately from images`() {
        val tools = SdkRepositoryParser.parseRepository(repo, repoUrl, WIN_X64).tools
        assertEquals(setOf(4), SdkRepositoryParser.platformApiLevels(tools))
    }

    @Test
    fun `addons list keeps only system image sites and resolves relative URLs`() {
        val xml = """<common:site-list xmlns:sdk="s" xmlns:common="c" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <site xsi:type="sdk:sysImgSiteType"><displayName>Android System Images</displayName><url>sys-img/android/sys-img2-4.xml</url></site>
  <site xsi:type="sdk:addonSiteType"><displayName>Google Inc.</displayName><url>addon2-3.xml</url></site>
</common:site-list>"""
        val sites = SdkRepositoryParser.parseAddonsList(xml, "https://dl.google.com/android/repository/addons_list-6.xml")
        assertEquals(1, sites.size)
        assertEquals("https://dl.google.com/android/repository/sys-img/android/sys-img2-4.xml", sites.single().url)
    }

    @Test
    fun `XML with a DOCTYPE is rejected`() {
        val xxe = """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><x>&e;</x>"""
        assertFailsWith<Exception> { SdkRepositoryParser.parseAddonsList(xxe, "https://example.com/a.xml") }
    }
}

class ThirdPartySourceTest {
    private fun feed(vararg items: Triple<String, String, Long>): String = buildString {
        append("""<rss xmlns:media="http://video.search.yahoo.com/mrss/" version="2.0"><channel>""")
        for ((title, md5, size) in items) {
            append("""<item><title><![CDATA[$title]]></title><link>https://sf.example$title/download</link><pubDate>Fri, 25 Mar 2022 10:44:25 UT</pubDate>""")
            append("""<media:content filesize="$size"><media:hash algo="md5">$md5</media:hash></media:content></item>""")
        }
        append("</channel></rss>")
    }

    @Test
    fun `android-x86 maps file names to versions and only offers ISOs`() {
        val xml = feed(
            Triple("/Release 9.0/android-x86_64-9.0-r2.iso", "e9ba", 965738496),
            Triple("/Release 9.0/android-x86_64-9.0-r2-k49.iso", "024d", 963641344),
            Triple("/Release 9.0/android-x86-9.0-r2.i686.rpm", "dead", 1),
        )
        val images = AndroidX86Source.toImages(SourceForgeFeed.parse(xml), "Release 9.0")
        assertEquals(2, images.size)
        val plain = images.first { it.kernelInfo == null }
        assertEquals(28, plain.apiLevel)
        assertEquals("9", plain.androidVersion)
        assertEquals(Abi.X86_64, plain.abi)
        assertEquals(TriState.NO, plain.hasGms)
        assertEquals(ChecksumAlgo.MD5, plain.checksum?.algo)
        assertEquals(965738496, plain.sizeBytes)
        assertEquals(ImageStatus.AVAILABLE, plain.baseStatus)
        assertEquals("Kernel variant k49", images.first { it.kernelInfo != null }.kernelInfo)
    }

    @Test
    fun `android-x86 1_6 is found and old revisions collapse to newest`() {
        val xml = """<rss xmlns:media="m"><channel>
          <item><title><![CDATA[/Release 1.6-r2/android-x86-1.6-r2.iso]]></title><link>https://sf/a</link><pubDate>Thu, 18 Mar 2010 09:58:57 UT</pubDate><media:content filesize="54661120"><media:hash algo="md5">beef</media:hash></media:content></item>
          <item><title><![CDATA[/Release 1.6-r2/android-x86-1.6-r1.iso]]></title><link>https://sf/b</link><pubDate>Thu, 18 Mar 2009 09:58:57 UT</pubDate><media:content filesize="1"><media:hash algo="md5">old</media:hash></media:content></item>
        </channel></rss>"""
        val images = AndroidX86Source.toImages(SourceForgeFeed.parse(xml), "Release 1.6-r2")
        val only = images.single()
        assertEquals(4, only.apiLevel)
        assertEquals("1.6", only.androidVersion)
        assertEquals(Abi.X86, only.abi)
        assertEquals("beef", only.checksum?.value)
    }

    @Test
    fun `testing folder and release candidates are experimental`() {
        val xml = feed(Triple("/Testing/android-x86-6.0_20160129.iso", "a", 1), Triple("/Release 5.1/android-x86-5.1-rc1.iso", "b", 1))
        val testing = AndroidX86Source.toImages(SourceForgeFeed.parse(xml), "Testing")
        assertTrue(testing.all { it.baseStatus == ImageStatus.EXPERIMENTAL })
    }

    @Test
    fun `bliss builds are archived, split FOSS from Gapps, and never guess the Android version`() {
        val xml = feed(
            Triple("/Official/BlissOS16/FOSS/Generic/Bliss-v16.9.7-x86_64-OFFICIAL-foss-20241011.iso", "a", 2),
            Triple("/Official/BlissOS16/FOSS/Generic/Bliss-v16.9.7-x86_64-OFFICIAL-foss-20240912.iso", "older", 1),
            Triple("/Official/BlissOS16/Gapps/Generic/Bliss-v16.9.7-x86_64-OFFICIAL-gapps-20241011.iso", "b", 2),
            Triple("/Official/BlissOS16/FOSS/Generic/Changelog-Bliss-v16.9.7-x86_64-OFFICIAL-foss-20241011.txt", "c", 2),
        )
        val images = BlissOsSource.toImages(SourceForgeFeed.parse(xml))
        assertEquals(2, images.size)
        val foss = images.first { it.flavor == ImageFlavor.PC_PORT }
        assertEquals("a", foss.checksum?.value, "keeps only the newest build")
        assertEquals(TriState.NO, foss.hasGms)
        assertNull(foss.androidVersion)
        assertTrue(images.all { it.baseStatus == ImageStatus.EXPERIMENTAL })
        val gapps = images.first { it.flavor == ImageFlavor.PC_PORT_GAPPS }
        assertEquals(TriState.YES, gapps.hasGms)
        assertEquals(TriState.UNKNOWN, gapps.hasPlayStore)
        assertNotNull(gapps.licenseNote)
    }

    @Test
    fun `official LineageOS entries are source only without a download`() {
        assertTrue(LineageSource.officialEntries.all { it.baseStatus == ImageStatus.SOURCE_ONLY && it.downloadUrl == null })
    }

    @Test
    fun `community LineageOS parse lists bundles as experimental without one-click install`() {
        val json = """[{"tag_name":"v2026.10.20","published_at":"2026-10-20T04:18:06Z","assets":[
            {"name":"UTM-VM-lineage-24.0-20261020-jqssun-virtio_x86_64.zip","size":1198641966},
            {"name":"boot_x86_64.img","size":30306304}]}]"""
        val entry = LineageSource.communityEntries(json).single()
        assertEquals(Abi.X86_64, entry.abi)
        assertEquals(ImageStatus.EXPERIMENTAL, entry.baseStatus)
        assertNull(entry.downloadUrl)
    }
}

class HostCompatibilityTest {
    private fun image(abi: Abi, api: Int = 34) = SdkRepositoryParser.parseSysImgSite(
        """<x xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"><remotePackage path="system-images;android-$api;default;${abi.id}">
          <type-details><api-level>$api</api-level><abi>${abi.id}</abi></type-details><revision><major>1</major></revision>
          <archives><archive><complete><size>1</size><url>a.zip</url></complete></archive></archives></remotePackage></x>""",
        "https://example.com/s.xml", WIN_X64,
    ).images.single()

    @Test
    fun `x86_64 host accelerates x86 images and rejects ARM`() {
        assertEquals(CompatLevel.ACCELERATED, HostCompatibility.evaluate(image(Abi.X86_64), WIN_X64, true).level)
        assertEquals(CompatLevel.UNSUPPORTED, HostCompatibility.evaluate(image(Abi.ARM64_V8A), WIN_X64, true).level)
    }

    @Test
    fun `apple silicon needs arm64 at API 21 or newer`() {
        val mac = HostInfo(HostOs.MACOS, HostArch.ARM64)
        assertEquals(CompatLevel.ACCELERATED, HostCompatibility.evaluate(image(Abi.ARM64_V8A), mac, true).level)
        assertEquals(CompatLevel.UNSUPPORTED, HostCompatibility.evaluate(image(Abi.X86_64), mac, true).level)
        assertEquals(CompatLevel.UNSUPPORTED, HostCompatibility.evaluate(image(Abi.ARM64_V8A, api = 19), mac, true).level)
    }

    @Test
    fun `no emulator published means unsupported regardless of ABI`() {
        assertEquals(CompatLevel.UNSUPPORTED, HostCompatibility.evaluate(image(Abi.ARM64_V8A), LINUX_ARM, false).level)
    }
}
