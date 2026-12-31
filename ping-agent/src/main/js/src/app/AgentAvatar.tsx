import { useEffect, useState } from "react";
import { avatarInitial, avatarToneIndex, isImageAvatar } from "./avatarUtils";

type Props = {
    agent?: { name?: string | null; avatar?: string | null } | null;
    iconClassName?: string;
};

export default function AgentAvatar({ agent }: Props) {
    const avatar = agent?.avatar?.trim() ?? "";
    const name = agent?.name ?? "";
    const [imageFailed, setImageFailed] = useState(false);

    useEffect(() => {
        setImageFailed(false);
    }, [avatar]);

    if (avatar && !imageFailed && isImageAvatar(avatar)) {
        return (
            <img
                src={avatar}
                alt={name}
                className="h-full w-full rounded-[inherit] object-cover"
                onError={() => setImageFailed(true)}
            />
        );
    }
    if (avatar && !isImageAvatar(avatar) && avatar.length <= 8) {
        return (
            <span className="flex h-full w-full items-center justify-center overflow-hidden rounded-[inherit] leading-none">
                {avatar}
            </span>
        );
    }

    const initial = avatarInitial(name);
    const tone = avatarToneIndex(name || "agent");
    return (
        <span
            className={`avatar-tone-${tone} flex h-full w-full items-center justify-center rounded-[inherit] font-semibold select-none`}
            style={{ containerType: "inline-size" }}
            aria-hidden="true"
        >
            <span style={{ fontSize: "clamp(8px, 40cqi, 24px)", lineHeight: 1 }}>{initial}</span>
        </span>
    );
}
