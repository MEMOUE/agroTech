package com.agrotech.agroauth.service;

import com.agrotech.agroauth.dto.*;
import com.agrotech.agroauth.entity.Role;
import com.agrotech.agroauth.entity.User;
import com.agrotech.agroauth.exception.UserAlreadyExistsException;
import com.agrotech.agroauth.otp.OtpException;
import com.agrotech.agroauth.otp.OtpService;
import com.agrotech.agroauth.repository.UserRepository;
import com.agrotech.agroauth.security.JwtUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PhoneAuthServiceTest {

    private static final String PHONE = "+2250612345678";
    private static final String EMAIL = "+2250612345678@agro.tel";

    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private JwtUtil jwtUtil;
    @Mock private OtpService otpService;

    @InjectMocks private PhoneAuthService service;

    private User user(boolean enabled) {
        return User.builder().id(1L).username("jean").name("Jean").email(EMAIL)
                .password("x").role(Role.AGRICULTEUR).enabled(enabled).build();
    }

    @Test
    void loginRequest_unknownNumber_returns404_andSendsNothing() {
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.requestLoginCode(PHONE))
                .isInstanceOfSatisfying(OtpException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(otpService, never()).issue(anyString(), any());
    }

    @Test
    void loginRequest_disabledAccount_returns403() {
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user(false)));

        assertThatThrownBy(() -> service.requestLoginCode(PHONE))
                .isInstanceOfSatisfying(OtpException.class,
                        e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void loginRequest_knownNumber_issuesCode() {
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user(true)));

        service.requestLoginCode(PHONE);
        verify(otpService).issue(PHONE, null);
    }

    @Test
    void registerRequest_numberAlreadyUsed_returnsConflict() {
        PhoneRegisterRequest req = new PhoneRegisterRequest();
        req.setUsername("jean");
        req.setName("Jean");
        req.setPhone(PHONE);
        when(userRepository.existsByUsername("jean")).thenReturn(false);
        when(userRepository.existsByEmail(EMAIL)).thenReturn(true);

        assertThatThrownBy(() -> service.requestRegisterCode(req))
                .isInstanceOf(UserAlreadyExistsException.class)
                .hasMessageContaining("numéro");
        verify(otpService, never()).issue(anyString(), any());
    }

    @Test
    void verify_withPendingRegistration_createsPasswordlessUserAndReturnsToken() {
        OtpVerifyRequest req = new OtpVerifyRequest();
        req.setPhone(PHONE);
        req.setCode("123456");
        when(otpService.verify(PHONE, "123456")).thenReturn(new OtpService.Verified(
                new OtpService.PendingRegistration("jean", "Jean", Role.AGRICULTEUR)));
        when(passwordEncoder.encode(anyString())).thenReturn("hash");
        when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
        when(jwtUtil.generateToken("jean", "AGRICULTEUR")).thenReturn("jwt");

        AuthResponse res = service.verify(req);

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(saved.capture());
        assertThat(saved.getValue().getEmail()).isEqualTo(EMAIL);
        assertThat(saved.getValue().getPassword()).isEqualTo("hash");
        assertThat(res.getToken()).isEqualTo("jwt");
        assertThat(res.getUsername()).isEqualTo("jean");
    }

    @Test
    void verify_login_returnsTokenForExistingUser() {
        OtpVerifyRequest req = new OtpVerifyRequest();
        req.setPhone(PHONE);
        req.setCode("123456");
        when(otpService.verify(PHONE, "123456")).thenReturn(new OtpService.Verified(null));
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user(true)));
        when(jwtUtil.generateToken("jean", "AGRICULTEUR")).thenReturn("jwt");

        assertThat(service.verify(req).getToken()).isEqualTo("jwt");
        verify(userRepository, never()).save(any());
    }
}
