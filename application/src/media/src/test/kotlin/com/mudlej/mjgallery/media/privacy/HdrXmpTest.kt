package com.mudlej.mjgallery.media.privacy

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal const val CONTAINER_XMP = """<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Adobe XMP Core 5.1.2">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description
        xmlns:Container="http://ns.google.com/photos/1.0/container/"
        xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
        xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/"
        hdrgm:Version="1.0">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item
             Item:Semantic="Primary"
             Item:Mime="image/jpeg"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item
             Item:Semantic="GainMap"
             Item:Mime="image/jpeg"
             Item:Length="LENGTH"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""

internal const val GAIN_MAP_XMP = """<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="XMP Core 5.5.0">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
        xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/"
        hdrgm:Version="1.0"
        hdrgm:HDRCapacityMin="0.58496249"
        hdrgm:HDRCapacityMax="2"
        hdrgm:BaseRenditionIsHDR="False">
      <hdrgm:GainMapMin>
        <rdf:Seq>
          <rdf:li>-0.15200314</rdf:li>
          <rdf:li>-0.074000597</rdf:li>
          <rdf:li>0</rdf:li>
        </rdf:Seq>
      </hdrgm:GainMapMin>
      <hdrgm:GainMapMax>
        <rdf:Seq>
          <rdf:li>2</rdf:li>
          <rdf:li>1.8073548</rdf:li>
          <rdf:li>1.5849625</rdf:li>
        </rdf:Seq>
      </hdrgm:GainMapMax>
      <hdrgm:Gamma>
        <rdf:Seq>
          <rdf:li>1</rdf:li>
          <rdf:li>1.1111112</rdf:li>
          <rdf:li>0.90909088</rdf:li>
        </rdf:Seq>
      </hdrgm:Gamma>
      <hdrgm:OffsetSDR>
        <rdf:Seq>
          <rdf:li>0.0099999998</rdf:li>
          <rdf:li>0.02</rdf:li>
          <rdf:li>0.029999999</rdf:li>
        </rdf:Seq>
      </hdrgm:OffsetSDR>
      <hdrgm:OffsetHDR>
        <rdf:Seq>
          <rdf:li>0.015</rdf:li>
          <rdf:li>0.025</rdf:li>
          <rdf:li>0.035</rdf:li>
        </rdf:Seq>
      </hdrgm:OffsetHDR>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""

class HdrXmpTest {
    private val container = CONTAINER_XMP.replace("LENGTH", "2523")

    @Test fun `the platform's container packet passes and names the map length`() {
        assertTrue(HdrXmp.container(container, 2523))
        assertTrue(HdrXmp.container(container, null))
        assertFalse(HdrXmp.container(container, 2524))
        assertTrue(HdrXmp.container(container + "\n\u0000\u0000  ", 2523))
    }

    @Test fun `the platform's gain map packet passes in sequence and attribute forms`() {
        assertTrue(HdrXmp.gainMap(GAIN_MAP_XMP))
        val single = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
            <rdf:Description rdf:about="" xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/" hdrgm:Version="1.0"
            hdrgm:GainMapMin="0" hdrgm:GainMapMax="2.5" hdrgm:Gamma="1" hdrgm:OffsetSDR="0.015625" hdrgm:OffsetHDR="0.015625"
            hdrgm:HDRCapacityMin="0" hdrgm:HDRCapacityMax="2.5" hdrgm:BaseRenditionIsHDR="False"/></rdf:RDF></x:xmpmeta>"""
        assertTrue(HdrXmp.gainMap(single))
        val wrapped = "<?xpacket begin=\"\u00EF\u00BB\u00BF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>$single<?xpacket end=\"w\"?>"
        assertTrue(HdrXmp.gainMap(wrapped))
    }

    @Test fun `each packet fails as the other kind`() {
        assertFalse(HdrXmp.gainMap(container))
        assertFalse(HdrXmp.container(GAIN_MAP_XMP, null))
    }

    @Test fun `any other property element namespace or form fails`() {
        val bad = listOf(
            container.replace("hdrgm:Version=\"1.0\">", "hdrgm:Version=\"1.0\" xmlns:exif=\"http://ns.adobe.com/exif/1.0/\" exif:DateTimeOriginal=\"2026\">"),
            container.replace("hdrgm:Version=\"1.0\">", "hdrgm:Version=\"1.0\" xmp:CreatorTool=\"Camera\">"),
            container.replace("<Container:Directory>", "<dc:creator>Someone</dc:creator><Container:Directory>"),
            container.replace("Item:Mime=\"image/jpeg\"/>", "Item:Mime=\"image/jpeg\" Item:Padding=\"0\"/>"),
            container.replace("Item:Semantic=\"Primary\"", "Item:Semantic=\"MotionPhoto\""),
            container.replace("Item:Length=\"2523\"", "Item:Length=\"25x3\""),
            container.replace("xmlns:Item=\"http://ns.google.com/photos/1.0/container/item/\"", "xmlns:Item=\"http://example.com/\""),
            container.replace("<rdf:Seq>", "<rdf:Seq><!-- secret -->"),
            container.replace("<rdf:Seq>", "<rdf:Seq>secret"),
            container.replace("x:xmptk=\"Adobe XMP Core 5.1.2\"", "x:xmptk=\"Adobe &amp; Core\""),
            container.replace("rdf:Description\n", "rdf:Description rdf:about=\"urn:secret\"\n"),
            container + container,
            "",
            "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">",
        )
        bad.forEachIndexed { index, xmp -> assertFalse(HdrXmp.container(xmp, 2523), "case $index") }
        val badMaps = listOf(
            GAIN_MAP_XMP.replace("<rdf:li>2</rdf:li>", "<rdf:li>two</rdf:li>"),
            GAIN_MAP_XMP.replace("hdrgm:BaseRenditionIsHDR=\"False\"", "hdrgm:BaseRenditionIsHDR=\"Maybe\""),
            GAIN_MAP_XMP.replace("hdrgm:HDRCapacityMax=\"2\"", "hdrgm:HDRCapacityMax=\"2\" photoshop:City=\"Paris\""),
            GAIN_MAP_XMP.replace("<hdrgm:GainMapMin>", "<tiff:Make>Camera</tiff:Make><hdrgm:GainMapMin>"),
            GAIN_MAP_XMP.replace("hdrgm:Version=\"1.0\"", "hdrgm:Version=\"2.0\""),
            GAIN_MAP_XMP.replace("</rdf:Description>", "<hdrgm:Gamma>1</hdrgm:Gamma><hdrgm:Gamma>1</hdrgm:Gamma></rdf:Description>")
                .replace("hdrgm:Version", "hdrgm:Version"),
            "<?xpacket begin=\"\" id=\"other\"?>$GAIN_MAP_XMP<?xpacket end=\"w\"?>",
            GAIN_MAP_XMP.replace("<rdf:li>0</rdf:li>", "<rdf:li>0</rdf:li><rdf:li><rdf:Seq/></rdf:li>"),
        )
        badMaps.forEachIndexed { index, xmp -> assertFalse(HdrXmp.gainMap(xmp), "map case $index") }
    }
}
