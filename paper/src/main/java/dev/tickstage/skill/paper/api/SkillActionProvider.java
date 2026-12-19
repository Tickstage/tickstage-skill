package dev.tickstage.skill.paper.api;

import dev.tickstage.skill.core.ExtensionCall;
import dev.tickstage.skill.core.ExtensionSignature;

public interface SkillActionProvider {
    ExtensionSignature signature();

    void execute(ExtensionCall call);
}
