package com.shopflow.service;

import com.shopflow.entity.User;
import com.shopflow.exception.UsernameAlreadyExistsException;
import com.shopflow.repository.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class UserService {

    private final PasswordEncoder passwordEncoder;     // final: set once in the constructor, never changed
    private final UserRepository userRepository;

    public UserService(PasswordEncoder passwordEncoder, UserRepository userRepository) {
        this.passwordEncoder = passwordEncoder;
        this.userRepository = userRepository;
    }

    public User registerUser(String username, String rawPassword) {

        // 1) Friendly check first: the normal case gets a clear 409
        if (userRepository.existsByUsername(username)) {
            throw new UsernameAlreadyExistsException(username);
        }

        String hashPassword = passwordEncoder.encode(rawPassword);
        User newUser = new User(username, hashPassword, "Customer");

        // 2) The DB unique constraint is still the FINAL guard
        //    (two requests at the same instant can both pass the check above)
        return userRepository.save(newUser);
    }
}