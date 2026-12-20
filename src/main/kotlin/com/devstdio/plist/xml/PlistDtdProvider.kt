package com.devstdio.plist.xml

import com.intellij.javaee.ResourceRegistrar
import com.intellij.javaee.StandardResourceProvider

/** Maps Apple's DTD URL to the bundled copy so validation and completion work offline. */
class PlistDtdProvider : StandardResourceProvider {
    override fun registerResources(registrar: ResourceRegistrar) {
        registrar.addStdResource(PlistUtil.DTD_URL, "/dtd/PropertyList-1.0.dtd", PlistDtdProvider::class.java)
    }
}
