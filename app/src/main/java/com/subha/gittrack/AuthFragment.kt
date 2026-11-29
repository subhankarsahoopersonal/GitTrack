package com.subha.gittrack

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.subha.gittrack.databinding.FragmentAuthBinding
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder

class AuthFragment : Fragment() {

    private var _binding: FragmentAuthBinding? = null
    private val binding get() = _binding!!

    private lateinit var auth: FirebaseAuth
    private lateinit var googleSignInClient: GoogleSignInClient

    // Modern Activity Result API to handle the Google Sign-In intent securely
    private val signInLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account = task.getResult(ApiException::class.java)
            account?.idToken?.let { firebaseAuthWithGoogle(it) }
        } catch (e: ApiException) {
            Log.w("AUTH_DEBUG", "Google sign in failed", e)
            Toast.makeText(requireContext(), "Sign in failed.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAuthBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        auth = FirebaseAuth.getInstance()

        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(getString(R.string.my_web_client_id))
            .requestEmail()
            .build()

        googleSignInClient = GoogleSignIn.getClient(requireActivity(), gso)

        binding.btnGoogleSignIn.setOnClickListener {
            signInLauncher.launch(googleSignInClient.signInIntent)
        }

        // --- Heartbeat Animation Logic ---
        val scaleAnim = ObjectAnimator.ofPropertyValuesHolder(
            binding.tvHeart,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.4f), // Explicitly go from 100% to 140%
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.4f)
        )
        scaleAnim.duration = 400 // Speed of one heartbeat
        scaleAnim.repeatCount = ObjectAnimator.INFINITE // Loop forever
        scaleAnim.repeatMode = ObjectAnimator.REVERSE // Shrink back down

        // .post ensures the UI is completely drawn before we calculate the center point and start
        binding.tvHeart.post {
            binding.tvHeart.pivotX = binding.tvHeart.width / 2f
            binding.tvHeart.pivotY = binding.tvHeart.height / 2f
            scaleAnim.start()
        }
    }
    private fun firebaseAuthWithGoogle(idToken: String) {
        val credential = GoogleAuthProvider.getCredential(idToken, null)
        auth.signInWithCredential(credential)
            .addOnCompleteListener(requireActivity()) { task ->
                if (task.isSuccessful) {
                    val user = auth.currentUser
                    Toast.makeText(requireContext(), "Welcome, ${user?.email}!", Toast.LENGTH_SHORT).show()

                    // Trigger the navigation action to go to the Dashboard
                    findNavController().navigate(R.id.action_authFragment_to_homeFragment)

                } else {
                    Toast.makeText(requireContext(), "Authentication Failed.", Toast.LENGTH_SHORT).show()
                }
            }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // Prevent memory leaks
        _binding = null
    }
}