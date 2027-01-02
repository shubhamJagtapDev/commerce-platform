package com.commerce.stripemock.control;

import java.util.List;

/** The rules of one label, the oldest first. */
record FaultRuleListReply(List<FaultRuleReply> rules) {}
