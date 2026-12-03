package com.givi.ecommerce.userservice.dto;

import com.givi.ecommerce.userservice.enums.UserStatus;
import jakarta.validation.constraints.Email;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class UpdateUserRequest {

    @Email(message = "Email must be valid")
    @jakarta.validation.constraints.Size(min=3,max=100)
    private String email;

    @jakarta.validation.constraints.Size(min=3,max=255)
    private String fullName;

    @jakarta.validation.constraints.Size(max=20)
    private String phone;

    private UserStatus status;
}
