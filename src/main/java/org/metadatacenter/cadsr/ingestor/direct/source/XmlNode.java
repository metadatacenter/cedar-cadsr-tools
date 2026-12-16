package org.metadatacenter.cadsr.ingestor.direct.source;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One element of a caDSR export, read without a schema binding. The reader keeps the element name, its exact
 * character content, its children in document order and whether caDSR marked it {@code NULL="TRUE"}.
 */
public final class XmlNode {

  private final String name;
  private final boolean nullMarked;
  private boolean unreviewedAttribute;
  private final StringBuilder text = new StringBuilder();
  private final List<XmlNode> children = new ArrayList<>();

  void markUnreviewedAttribute() {
    unreviewedAttribute = true;
  }

  boolean needsReview() {
    return unreviewedAttribute || (nullMarked && (!text.toString().isBlank() || !children.isEmpty()));
  }

  XmlNode(String name, boolean nullMarked) {
    this.name = name;
    this.nullMarked = nullMarked;
  }

  void appendText(String characters) {
    text.append(characters);
  }

  void addChild(XmlNode child) {
    children.add(child);
  }

  public String name() {
    return name;
  }

  public boolean isNullMarked() {
    return nullMarked;
  }

  /** The character content exactly as it appears in the source, or null when caDSR marked the element as null. */
  public @Nullable String rawText() {
    return nullMarked ? null : text.toString();
  }

  public List<XmlNode> children() {
    return Collections.unmodifiableList(children);
  }

  /** The first child with the given name, or null. */
  public @Nullable XmlNode child(String childName) {
    for (XmlNode child : children) {
      if (child.name.equals(childName)) {
        return child;
      }
    }
    return null;
  }

  public List<XmlNode> children(String childName) {
    List<XmlNode> matching = new ArrayList<>();
    for (XmlNode child : children) {
      if (child.name.equals(childName)) {
        matching.add(child);
      }
    }
    return matching;
  }

  /** The trimmed text of a child, or null when it is absent, null-marked or blank. */
  public @Nullable String text(String childName) {
    XmlNode child = child(childName);
    if (child == null || child.nullMarked) {
      return null;
    }
    String value = child.text.toString().trim();
    return value.isEmpty() ? null : value;
  }

  /** The untrimmed text of a child, or null when it is absent or null-marked. Used for permissible value codes. */
  public @Nullable String exactText(String childName) {
    XmlNode child = child(childName);
    return child == null ? null : child.rawText();
  }
}
