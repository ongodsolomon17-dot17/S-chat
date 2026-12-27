package com.stech.schat.repository;

import com.stech.schat.model.PlatformSetting;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.UUID;

public interface PlatformSettingRepository extends JpaRepository<PlatformSetting, String> {}
